# 本地运行契约 v4：真实来源与微信只读核验

版本日期：2026-12-03（北京时间）；模型：GPT-6。继承 v3 的项目修订契约，新增下载与账号核验。没有实现草稿上传/写入/读回，不能据本版回执宣称全流程完成。

## 1. 原包从哪里来

定时任务的“完整图文包”通常是 ChatGPT 会话里的文件控件，并非普通 HTTPS 链接。会话 URL、文件控件、下载地址是三件不同的东西，不能把会话地址或 sandbox 引用直接交给 HTTP 下载器。

两种入口：

| 实际来源 | 操作 | 证据 |
|---|---|---|
| 已授权 HTTPS 下载地址 | `download ROOT SOURCE REQUEST.json` | HTTPS、预期哈希、完整性校验和脱敏下载回执 |
| 定时任务会话文件 | 在已登录会话点击对应完整包，等下载完成，再用 ingest 接收 | 会话和消息编号、文件名、真实下载完成事件、原包及来源哈希记录 |

浏览器下载入口不需要用户先找出签名直链。若连接器只返回内容引用、没有文件下载能力，应使用已授权的浏览器文件控件；禁止读取浏览器 Cookie、伪造附件地址或把自算哈希冒充生产端证明。

若上游没提供整包哈希，可先在隔离验证工作区检查包结构与图片清单，标注 `archive_sha256_producer=null`。此时仍未完成生产端整包哈希核验，不能将该项勾选为完成。应由生产端在生成原包后同时输出 SHA-256；内嵌图片哈希不能替代整包来源证明。

## 2. HTTPS 下载

命令前缀见 v3，三语言均支持：

```text
download ROOT SOURCE REQUEST.json
```

REQUEST.json 放在私有工作区，内容示例（占位值不能直接运行）：

```json
{"url":"https://example.com/article_FULL.zip","sha256":"生产端提供的64位小写十六进制哈希","parent":"-"}
```

| 字段 | 类型 | 必填 | 含义与来源 |
|---|---|---|---|
| url | 字符串 | 是 | 你有权下载的真实 HTTPS 文件地址；可含短期签名参数，不能包含用户名密码或 fragment |
| sha256 | 字符串 | 是 | 生产端输出的原包 SHA-256，64 位小写十六进制 |
| parent | 字符串 | 否 | 初稿默认 `-`；修订填已存在且通过 verify 的父版本哈希 |

只接受 HTTP 200，不跟随重定向，最长 60 秒，连接最长 10 秒，下载最多 32 MiB。下载完成后检查哈希、ZIP、资产并入库，再写 `SOURCE/downloads/SHA.json` 回执。回执保留 URL 的哈希和来源域，不存签名查询参数。请求文件不能提交 GitHub。

已有成功回执时，仍先 verify 原包和父版本，成功则直接返回该版本，不重复联网。没有回执但已有有效版本时允许重新 GET 并补回执；GET 失败不产生成功回执。未知结果不能被当作已成功。

`AIRING_CA_FILE` 可指定受信任 CA 的 PEM 文件，供受控测试/企业证书环境使用；不会关闭主机名或证书校验。默认不需要设置。Java 使用指定 CA 集合，Rust/curl 的根证书合并行为由各自 TLS 库决定。

## 3. 微信只读核验

```text
wechat-check ROOT SOURCE SHA
```

从进程环境读取 `WECHAT_APP_ID` 和 `WECHAT_APP_SECRET`，不将密钥写入源码、命令参数或回执。可由现有系统钥匙串向进程提供环境；不要在聊天里发送 AppSecret。三种运行实现不调用 Python，也不互相调用。显式 live 测试的可选钥匙串适配仅属于测试工具。

顺序：先 verify 对应原包 → 获取稳定 token（不强制刷新）→ 查询草稿数量 → 读取账号信息并核对“AI响铃” → 保存版本绑定回执。账号不一致、身份未返回、鉴权失败或网络异常均失败退出，不生成成功回执。API 错误仅输出错误码，不回显可能含凭据的上游 errmsg。

成功回执位于 `SOURCE/wechat-checks/SHA/check-时间.json`，含账号名、AppID 哈希、稿件哈希、检查时间、草稿数量、`write_performed=false`。这证明该时刻账号身份和草稿读取权限；不代表已经查重、上传素材、保存草稿、读回或获得公开发布权限。

## 4. 验证证据

- `tests/downloads.py`：本地真实 TLS 传输，覆盖三语言下载/回执互读、重复调用不联网、HTTP/重定向/超限/截断/哈希/ZIP/TLS 拒绝及失败清理。明确属于测试来源。
- 2026-12-03 从真实定时任务会话下载一个 10 文件原包；生产端 5 张 PNG 哈希全部匹配，三语言入库通过；未取得生产端整包哈希。
- `tests/wechat_live.py` 显式执行真实只读 API。三语言均确认 AI响铃，草稿数量为 49；缺失凭据负例均拒绝。原包、私有来源记录和真实回执留在本地工作区，不提交公开仓库。

```sh
python3 tests/downloads.py
# 仅在明确要访问真实账号时运行；不会写草稿：
python3 tests/wechat_live.py --archive /private/article_FULL.zip --workspace /private/check-workspace --keyring
```

已参考 HTTP/TLS 行为文档：[Java HttpsURLConnection](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/net/HttpURLConnection.html)、[reqwest ClientBuilder](https://docs.rs/reqwest/0.12/reqwest/blocking/struct.ClientBuilder.html)、[curl](https://curl.se/docs/manpage.html)。微信官方网页本次不可读取；只读接口依据本机既有实现，并由真实回包核实，不能据此推断尚未测试的写入参数。
