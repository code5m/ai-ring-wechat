# AI 响铃本地运行契约 v2

版本日期：2026-12-02（北京时间）。模型：GPT-6。本文说明 v1 之后已落地的差异；未列明部分继续遵循 [v1](runtime-contract.md)，完整版本进度以 [验收清单](completion-plan.md) 为准。

## 已实现：真实生产原包附件兼容

ZIP 仍必须包含六项平铺必需资产：`article_clean.html`、`cover_2400x1020.png`、`body_1.png` 至 `body_4.png`。

另允许零到四项平铺附件：`article.md`、`article_copy_offline.html`、`cover_editable.html`、`facts_sources.json`。未知、重复、缺失必需项或越界路径仍拒绝。32 MiB 原包和总解压大小限制覆盖全部附件。

原 ZIP 字节不变；所有附件原样落盘。清单顺序为六项必需资产，随后按上述四项附件顺序列出存在的文件。verify 对附件逐项比较原包字节并校验清单，三种语言共享此格式。六文件历史包及清单保持兼容。

## 回归验证入口

先按各语言 README 完成构建，再从仓库根目录运行：

```sh
python3 tests/smoke.py bash shell/ai-ring.sh --next java -cp java/out AiRing --next rust/target/debug/ai-ring-wechat
python3 tests/packages.py /path/to/01_原包
```

packages 测试只在临时工作区写入：覆盖六/七/十成员 fixture、未知附件拒绝、附件篡改检测、三种语言相互读取以及指定目录中的真实完整原包。使用本地计算的哈希仅用于兼容性测试，不能替代生产端来源证明。

## 尚未完成

本次附件修复没有实现下载、编辑导出回传、浏览器复验、微信写入或读回。完整目标保持不变，不因本地测试通过宣称完成。
