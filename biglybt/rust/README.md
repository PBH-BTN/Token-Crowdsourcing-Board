# Rust SDK

安装当前稳定版 Rust 与 Cargo。库使用 Rust 2021，提供同步客户端。按 [Java 说明](../java/)启动本机服务，在客户端终端设置同一组 `BIGLYBT_PORT` 和 `BIGLYBT_TOKEN`。从本目录运行以下命令。

```sh
cargo test --locked
cargo run --locked --example interop -- status
cargo run --locked --example interop -- peek "频道名"
```

单元测试不依赖服务。`status` 查询服务状态，`peek` 获取频道概况，不加入频道。接入自己的项目时，在 `Cargo.toml` 中按实际路径声明本地依赖。

```toml
[dependencies]
biglybt-sdk = { path = "../biglybt/rust" }
```

## 种子评论与分页

```rust
use biglybt_sdk::{Client, HistoryOptions, InfoHash, Torrent};
use std::time::Duration;

fn main() -> biglybt_sdk::Result<()> {
    let c = Client::from_env()?;
    if c.status()?.mode != "memory" {
        return Ok(());
    }
    let torrent = Torrent { hash: InfoHash([1; 20]), name: "Example".into() };
    c.join_comments(&torrent)?;
    c.send_comment(&torrent, "reader", "第一条评论")?;
    let first = c.comment_history(&torrent, HistoryOptions::default())?;
    let next = c.comment_history(&torrent, HistoryOptions {
        after: first.cursor,
        wait: Duration::from_millis(100),
        ..Default::default()
    })?;
    println!("{} {}", first.messages.len(), next.cursor);
    c.leave_comments(&torrent)
}
```

## 接口

- `Client::new(port, token)` 默认等待 30 秒，`Client::with_timeout(port, token, duration)` 可配置 1–180000 毫秒。`Client` 可克隆，副本共享连接池。在异步应用中应将同步调用放到阻塞线程池。
- `ddb_put`、`ddb_get`、`ddb_local`、`ddb_stats`、`ddb_delete` 接受字节切片。例如 `c.ddb_put(b"key", &[b"A", b"B"], false)?`。读取后检查 `timed_out`，超时可伴随部分数据。
- `peek_chat`、`join_chat`、`chat_info`、`send_chat`、`chat_history`、`leave_chat` 操作普通频道。`peek_comments` 可以查询种子讨论区而不订阅。离开后重新加入要重置游标。
- `InfoHash` 可由 20 字节数组构造或用字符串 `parse()` 解析。`put_rating`、`get_ratings`、`delete_rating` 管理分数与附言。`put_tags`、`get_tags`、`delete_tags` 用 `Related` 指定关联种子。
- `Error::Bridge { status, code, message }` 表示服务返回的错误。`InvalidArgument`、`Transport`、`Io`、`Json`、`Protocol` 分别保留本地验证、通信、读取和解析问题。请求失败后不要盲目重发写操作。

所有功能的示例见 [interop.rs](examples/interop.rs)。接口细节见[本机接口](../api.md)。
