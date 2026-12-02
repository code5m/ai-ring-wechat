# Java 版

需要 JDK 17+，无第三方依赖。从仓库根目录运行：

```bash
mkdir -p java/out
javac -encoding UTF-8 -d java/out java/src/main/java/AiRing.java
java -cp java/out AiRing verify /path/to/workspace x-123 <sha256>
```

命令及数据契约见 [统一协议](../docs/runtime-contract.md)。
