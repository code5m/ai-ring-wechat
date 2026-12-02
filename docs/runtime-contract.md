# AI 响铃：三语言本地运行契约 v1

本版将 [工作流规则](local-workflow/README.md) 中的原包校验、版本保留、本地预览及同步前证据检查落实为独立 CLI。不是对缺失的旧 Python 文件逐行翻译。Java、Rust、Shell 不互相调用，也不依赖 Python 运行。工作台与公开文章目录保持不变。

## 目录与命令

工作区必须是已存在、由当前用户控制的私有目录，不应放在公开仓库中。根目录可为调用方明确指定的真实路径；各子目录禁止软链接。来源 ID 由上游提供，使用小写字母开头、最长 41 字符的字母数字连字符，例如 x-123 或 daily-20261202-musk。必须按原帖、事件或日报身份稳定命名。

```text
ingest ROOT SOURCE ZIP SHA256 [PARENT_SHA256]
verify ROOT SOURCE SHA256
preview ROOT SOURCE SHA256
gate ROOT SOURCE SHA256 EVIDENCE_FILE SCREENSHOT
```

生产端必须提供预期 SHA-256，不能把下载端自行计算值当独立的来源证明。原包必须以 _FULL.zip 结尾。本版严格要求六个平铺成员（暂不接受额外附件或子目录）：

- `article_clean.html`
- `cover_2400x1020.png`
- `body_1.png`
- `body_2.png`
- `body_3.png`
- `body_4.png`

原包最大 32 MiB，解压总量最大 32 MiB。检查成员名、数量、重复项、解压、PNG 签名/IHDR、2400×1020 封面、正尺寸和 UTF-8 正文中四个按顺序引用的 img src。正文 src 必须为相对文件名或 ./文件名，不能嵌入额外图片。本校验不是完整的 HTML/PNG 解码或视觉验收。

收稿成功后：
```text
ROOT/01_原包/SOURCE/SHA256/
  archive.zip
  article_clean.html
  cover_2400x1020.png
  body_1.png ... body_4.png
  manifest.sha256
  parent.txt
  preview.html
```

同来源、同哈希且同父版本幂等；不同哈希另存，指定父版本时先校验父版本。修订稿由上游/V2 导出并重新打包，原包不覆盖。临时目录成功后移动到目标位置；每来源目录锁串行收稿。进程异常终止可能遗留 .lock/.stage-*，确认没有运行中的进程后由操作者清理。所有程序只适用于可信、私有、非对抗性的本地工作区，不抵御具有同等本地权限的并发恶意文件替换。不同语言可读取对方的存储格式。

verify 重新解包对照每个资产、清单、预览模板和原包 SHA。preview 只输出通过完整性检查的本地 HTML 路径；iframe 禁用脚本，不代表内容已通过安全审查或真实浏览器验收。仅在信任来源后打开本地预览。

## 同步前证据（不执行微信写入）

实际在 V2 或本地浏览器 390px 查看全文，保留真实截图，确认账号、鉴权、同通道出口白名单和草稿查重后，由受信任的核验环节生成以下文本（每行一项，顺序不限，不允许重复）：

```text
sha256=<最终原包SHA256>
screenshot_sha256=<截图SHA256>
viewport=390
title=pass
body=pass
cover=pass
image_order=pass
layout=pass
account=AI响铃
auth=pass
whitelist=pass
duplicate=clear
```

gate 只检查证据字段与版本/截图哈希匹配，不独立验证这些外部断言的真实性、时间或账号。返回 EVIDENCE_VALID_ONLY，不代表可以直接公开发布，也不是草稿入箱。不得编造证据。证据与截图留在本机，不能提交公开仓库。

## 明确边界

未实现 ChatGPT Library 直接下载、V2 项目 JSON 往返和浏览器自动验收、微信 token/IP 只读在线检测、素材上传、草稿创建/读回、真实幂等台账、定时任务或公开发布。当前仓库没有这些本地工具的实际源码和私有配置；这些模块需要独立接入及真实授权、网络与端到端验收。不要据 CLI 成功声称微信成功。未触发 CI。首次上线之前先运行 tests/smoke.py 与真实浏览器验收。
