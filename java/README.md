# Java 版

需要 JDK 17+、Maven；依赖 Jackson 和 Jsoup。从仓库根目录运行：

```bash
mvn -q -f java/pom.xml package
java -jar java/target/ai-ring-workflow-0.2.0.jar verify /path/to/workspace x-123 <sha256>
```

命令及数据契约见 [统一协议](../docs/runtime-contract.md)。
