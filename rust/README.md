# Rust 版

需要 Rust stable / Cargo，首次构建需获取 Cargo 依赖。

```bash
cargo build --manifest-path rust/Cargo.toml
cargo run --manifest-path rust/Cargo.toml -- verify /path/to/workspace x-123 <sha256>
```

命令及数据契约见 [运行协议 v5](../docs/runtime-contract-v5.md)。`Cargo.lock` 已提交，建议使用 `cargo build --locked --manifest-path rust/Cargo.toml` 构建。
