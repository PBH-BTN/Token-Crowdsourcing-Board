# 跨语言互联

在 `biglybt/` 下运行，脚本会生成一次性本机端口和令牌。无需启动桌面客户端或设置 `BIGLYBT_*`。首次构建需要网络访问 GitHub、Maven Central 与 crates.io。

- 准备 Python 3.9+、Git、JDK 17（含 `javac`）、Go 1.21+、当前稳定版 Rust 与 Cargo、CMake 3.18+ 和支持 C++17 的编译器。Windows 可用 Visual Studio C++ 工具链或带 `mingw32-make` 的 MinGW。
- Java 构建会复用匹配版本的 BiglyBT 与 azmsgsync 源码，缺失时获取指定提交。Rust 使用 `Cargo.lock`，C++ 使用已安装的库或下载并校验依赖。单语言用户可只构建[对应 SDK](../README.md)和[本机服务](../java/)。

```sh
python interop/run.py
python interop/run.py --skip-build --loopback
```

第一条命令构建四个样例并启动 `memory` 服务。第二条复用构建产物，通过 [localnet](../localnet/) 启动两个隔离节点。单独执行第二条时可去掉 `--skip-build`。`--build-dir PATH` 可以指定 Go、Rust、C++ 产物位置，默认是 `interop/build`。Java 产物放在 `java/build`。

两种模式均覆盖五类功能，每条命令应以退出码 0 结束，最后一行分别为

```text
PASS memory: 4 handoffs (DDB, chat, ratings, tags, comments)
PASS loopback: 4 handoffs (DDB, chat, ratings, tags, comments)
```

## 检查内容

| 写入者 | 读取者 | 两节点模式的方向 |
| --- | --- | --- |
| Java | Go | A → B |
| Go | Rust | B → A |
| Rust | C++ | A → B |
| C++ | Java | B → A |

每轮写入者用自己的编号生成测试数据，读取者独立重建预期值并断言内容，最后由写入者清理。任一步骤失败，脚本以非零状态退出并关闭测试服务。四个驱动都先检查服务模式，仅允许向已就绪且可写的 `memory` 或 `loopback` 服务写入测试记录。

- `memory` 验证四个独立客户端通过同一本机服务交接二进制 DDB 多值记录、中文聊天消息、评分与附言、源种子及关联种子的标签、种子评论。还检查消息游标和退出后的订阅数。此模式不使用真实 DHT 或聊天同步网络。
- `--loopback` 在两个独立节点上使用 BiglyBT DHT 和 azmsgsync。接收端预先加入频道与种子讨论区，再由发送端发布。读取者检查二进制多值、评分附言和关联标签，还会分别等待最多 15 秒接收聊天和评论消息，确认昵称、文字与远端发送标志 `mine=false`。任意一项读取超时、缺失预期结果或服务仍持有未释放的订阅都视为失败。节点关闭时会输出各自的 UDP 收包计数。
- 两项测试均不访问公共聊天室或向公共 DHT 发布记录。现网可达性应单独验证，详见 [Java 运行说明](../java/)。

## 复用样例

四个样例都支持 `status` 和 `peek "频道名"`，需要先把进程环境变量 `BIGLYBT_PORT` 和 `BIGLYBT_TOKEN` 设为已启动服务的端口和令牌。`status` 显示服务状态，`peek` 不加入频道。详细命令见 [Java](../java/)、[Go](../go/)、[Rust](../rust/)、[C++](../cpp/)。

测试动作 `write`、`read`、`cleanup` 接收写入者名称 `java`、`go`、`rust` 或 `cpp`。例如在同一 `memory` 服务上，从 `biglybt/` 运行以下命令可单独复现 Go 到 Rust 的交接。

```sh
cd go
go run ./cmd/interop write go
cd ../rust
cargo run --locked --example interop -- read go
cd ../go
go run ./cmd/interop cleanup go
```

若只需要交换 DDB、评分和标签，动作名改为 `write-data`、`read-data`、`cleanup-data`。路径与构建选项可用 `python interop/run.py --help` 查看。
