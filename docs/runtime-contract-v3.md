# 本地运行契约 v3：编辑项目与修订稿

版本：2026-12-03，北京时间；模型：GPT-6。继承 v2 的原包格式，本文替代旧版构建和测试入口。完整目标仍以 completion-plan.md 为准。

## 能完成什么

从已入库原稿导出带图片的 V2 JSON 项目，在现有 V2 编辑器修改并保存 JSON，再导入为独立修订版本。原稿保留，修订稿记录父版本。微信草稿上传和读回仍待实现。

## 构建与命令

在仓库根目录执行 `mvn -q -f java/pom.xml package` 和 `cargo build --locked --manifest-path rust/Cargo.toml`。Shell 无需编译，依赖见 shell/README.md。Java 旧 java/out 目录不再是本版测试入口。

三种独立实现的命令前缀分别为：

| 实现 | 命令前缀 |
|---|---|
| Java | `java -jar java/target/ai-ring-workflow-0.2.0.jar` |
| Rust | `rust/target/debug/ai-ring-wechat` |
| Shell | `bash shell/ai-ring.sh` |

在前缀后添加以下参数：

| 操作 | 参数 | 结果 |
|---|---|---|
| 导出项目 | `project-export ROOT SOURCE SHA OUTPUT.json` | 新建自带图片的 JSON；拒绝覆盖已有输出 |
| 保存修订 | `project-import ROOT SOURCE PARENT_SHA PROJECT.json` | 输出新版本目录，目录名为最终原包 SHA-256 |
| 再次预览 | `preview ROOT SOURCE NEW_SHA` | 输出新版本 preview.html 路径 |
| 检查完整性 | `verify ROOT SOURCE NEW_SHA` | 逐项校验原包、资产、清单和版本信息 |

ROOT 是已存在的工作区目录；SOURCE 是原稿入库时使用的来源标识；SHA 必须来自该来源下已验证的版本。不要把文章标题用作 SOURCE。

## 顺序与规则

1. 先 verify 原版本，再导出项目。导出的 JSON 不会自动打开编辑器。
2. 在现有 V2 编辑器导入 JSON，修改标题、正文或图片，保存新的 JSON 文件。
3. 用原版本哈希作为 PARENT_SHA 导入新 JSON。要求 version=2、非空标题、一张封面和四张按正文顺序排列的 PNG。图片必须内嵌，封面保持 2400×1020。项目上限 64 MiB；生成原包及总解压资产上限 32 MiB。
4. 修订包保留六项核心资产，不复制可能已过期的 Markdown、离线页和来源附件。原版附件仍保留在父版本中。
5. 编辑元数据保存在 HTML 的 ai-ring-project meta 中，导出时恢复。旧 mediaId 清除，不能将旧微信素材标识当作新版本回执。
6. 必须使用新哈希再次预览和验收。旧证据绑定旧哈希，不能用于新稿；gate 仍只是证据一致性校验，不会替代人工视觉检查或微信账号核验。

当前拒绝脚本、iframe、表单、事件属性、srcset 等内容，但不宣称这是完整 HTML 安全净化器。项目往返已验证不等于 V2 编辑器真实交互和微信兼容性已验收。

## 已验证与待验证

2026-12-03：Java Maven 打包成功；Rust 构建及 locked 检查成功；27 组导出/导入/再导出组合通过；验证原稿保留、父版本、标题、摘要、作者、字号、封面、四图和旧 mediaId 清除。拒绝覆盖输出、缺图、远程图片、脚本内容。11 份真实原包完成三语言入库和互相 verify。

测试命令：

```sh
python3 tests/projects.py
python3 tests/packages.py /path/to/01_原包
python3 tests/smoke.py bash shell/ai-ring.sh --next java -jar java/target/ai-ring-workflow-0.2.0.jar --next rust/target/debug/ai-ring-wechat
```

尚缺：真实编辑器交互、修订全文视觉验收、在线收取、微信上传/草稿写入/读回、台账与失败恢复、远端提交验证。以上测试没有执行微信写操作。
