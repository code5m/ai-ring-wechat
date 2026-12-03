# 三语言运行协议 V5

日期：2026-12-03；模型：GPT-6；本版在 V4 基础上新增只读草稿清单。其他规则继续见 [V4](runtime-contract-v4.md)。

## 草稿分页读取

三语言命令均为 `wechat-inventory ROOT SOURCE SHA`，凭据与 `wechat-check` 相同。先验证原包和账号，再按每页 20 条读取 `draft/batchget`，保留每条草稿的完整 `news_item`，包括多文章草稿。

读取上限 2000 条；超限直接失败。每页验证总数、实际条数、media_id 唯一性、文章标题和正文，最后再次核对总数。中途失败、空页、重复 media_id 或总数变化均不保存成功回执。

回执沿用 `wechat-checks/SHA/`，状态为 `wechat-inventory-read`，`drafts` 为清单，`duplicate_verdict=not_evaluated`，`write_performed=false`。清单包含私有草稿正文，应保存在私有工作目录，不提交 GitHub。

总数一致不能证明读取期间没有人编辑草稿，也不能证明同数量替换没有发生。该清单仅作读取记录；真正创建前仍需重新查重，且不能把此状态当成重复检查通过或允许写入的凭证。

## 验证

2026-12-03，Java Maven 打包和 Rust locked 构建通过。显式真实只读测试 `tests/wechat_live.py --inventory` 在 Java / Rust / Shell 均读取 49 条草稿（3 页），media_id 唯一性与回执数量一致，缺失凭据负例通过。没有调用上传、创建、修改或发布接口。

分页异常分支尚未完成可重复的故障注入测试。重复候选判定、写入前持久化台账、单篇草稿写入和读回仍待完成。

## 重复候选判定

`wechat-duplicate-scan ROOT SOURCE SHA INVENTORY PROJECT.json` 读取已经完成的 `wechat-inventory` 回执和 V2 项目 JSON，按标题、非空 `sourceUrl` 精确比较，输出 `no-exact-match` 或 `duplicate-candidates`。候选会列出 media_id、标题和命中原因；它不做语义相似判断，也不允许把候选直接当作安全写入结论。写入前必须重新读取远端清单。

三语言均已用真实 49 条草稿清单和导出的项目 JSON 完成本地交叉验证，结果为 0 个候选，没有触发微信写操作。下一步是把该判定接到账本、上传和单篇写入恢复流程。

## 定时批次入口

`bash shell/wechat-batch.sh ROOT SOURCE SHA PROJECT.json` 使用 `wechat-ledger/.batch.lock` 保证单实例，生成批次事件 JSON，执行一次分页清单并保存回执路径。批次只读，不自动创建或发布；异常会将事件标为 `failed`，下一次运行可依据事件和回执恢复。定时器只应调用此入口，不应直接调用 `draft/add`。

## 写入前台账

`wechat-intent ROOT SOURCE SHA PROJECT.json` 在 `SOURCE/wechat-ledger/` 创建 `state=pending` 的不可覆盖意图记录，绑定原包 SHA 和标题，且明确 `write_performed=false`、`outcome_unknown=false`。它不是微信成功回执。`wechat-create` 会自行建立写入台账，写入异常时按台账和重新盘点结果恢复，不能自动重试创建。

## 草稿写入

`wechat-create ROOT SOURCE SHA PROJECT.json INVENTORY.json DUPLICATE.json` 强制要求同一 SHA 的分页清单和 `no-exact-match` 判定。Java、Rust、Shell 均已接入封面/正文素材上传、`draft/add` 和 `draft/get` 读回校验；Shell 通过 ffmpeg 将 PNG 封面转为 JPEG，Java 和 Rust 使用内置 PNG→JPEG 转换。创建超时不得自动重试。

2026-12-03 已在 AI响铃真实账号执行一次 Java 写入验收：首次创建返回后读回严格内容片段比较失败，未自动重试；随后重新分页发现总数由 49 变为 50，定位新 media_id，并通过 `wechat-recover` 重新 `draft/get`，标题和正文非空校验通过，生成 `recovered-readback-verified` 台账。没有调用发布接口。Rust/Shell 的真实写入仍只完成构建，未再次创建。

2026-12-03 后续补做 Rust 与 Shell 的真实写入。Rust 创建和读回通过；Shell 创建后读回返回令牌错误，重新盘点定位唯一新草稿，再用修复后的恢复命令完成 `draft/get`。Shell 写入前将 `writing` 台账落盘，异常时保留结果待确认状态；恢复另生成 `recovered-readback-verified` 回执。三语言均未调用发布接口。

图文读回使用 `tests/wechat_readback_assets.py`：从微信草稿清单读取正文和图片链接，核对纯文本、四图内容及顺序、封面图像。微信会压缩和缩放图片，因此比较缩放后的平均色差；报告留在私有工作区。2026-12-03 三条真实草稿均通过。Rust 草稿的清单没有返回 `thumb_media_id`，但 `thumb_url` 的图像与原封面匹配。

Rust 后续修正了写入台账：通过输入校验与鉴权后建立同一条记录；`draft/add` 结果不明时标为 `outcome-unknown`，创建成功后保存 media_id 并标为 `created-readback-pending`，读回通过后更新为 `readback-verified`。已编译并验证失败前置条件不会留下写入台账；修正后未再次创建真实草稿。
