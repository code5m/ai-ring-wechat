# Java 版

需要 JDK 17+、Maven；依赖 Jackson 和 Jsoup。从仓库根目录运行：

```bash
mvn -q -f java/pom.xml package
java -jar java/target/ai-ring-workflow-0.2.0.jar verify /path/to/workspace x-123 <sha256>
```

命令及数据契约见 [统一协议](../docs/runtime-contract.md)。

## Java 网页工作台

```bash
java -jar java/target/ai-ring-workflow-0.2.0.jar studio /path/to/workspace source-id <sha256> 18765
```

打开 http://127.0.0.1:18765 。页面沿用 V2 编辑台布局，自动载入指定原包；原版 HTML 保留。原有 `preview` 命令仍为简单静态验稿页。

“发送到公众号草稿箱”会确认一次，保存当前工程为修订版本，重新核对 AI响铃账号及草稿箱重复项，再上传封面和四张正文图片、创建草稿并读回。当前只支持内嵌 PNG、四张正文图片；请关闭“将封面作为正文首图”。原创、赞赏、封面焦点裁剪仍仅为预览/导出设置，发送使用原始封面，微信侧会重新处理。

凭据从 `WECHAT_APP_ID` / `WECHAT_APP_SECRET` 读取；本机已有解锁的 BrowserOS 账号可使用 `python3 tests/studio_launch.py ROOT SOURCE SHA 18765` 启动。启动本身不会调用微信或创建草稿。凭据不传给页面。只监听 127.0.0.1，接口校验会话和同源请求。

同一修订版本的发送记录保存在来源目录 `studio/send-<sha>.json`；成功或结果不确定都会阻止再次发送。失败时先查记录与微信草稿箱，不能直接重复创建。现有 CLI `wechat-recover` 可按已知 media_id 读回恢复；页面尚未提供恢复按钮。

验证：`python3 tests/studio.py ROOT SOURCE SHA` 检查页面、工程加载、会话/来源限制与非法修订拒绝，不发送草稿。新增网页按钮尚未取得真实点击写入验收，原有 Java CLI 真实写入读回证据仍单独保留。
