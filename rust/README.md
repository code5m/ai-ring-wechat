# Rust 版

需要 Rust stable / Cargo，首次构建需获取 Cargo 依赖。

```bash
cargo build --manifest-path rust/Cargo.toml
cargo run --manifest-path rust/Cargo.toml -- verify /path/to/workspace x-123 <sha256>
```

命令及数据契约见 [统一协议](../docs/runtime-contract.md)。本次提交未生成 Cargo.lock（待首次真实构建生成并提交）。
