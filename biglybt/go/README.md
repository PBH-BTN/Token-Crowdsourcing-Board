# Go SDK

使用 Go 1.21 或更高版本，仅依赖标准库。先按 [Java 说明](../java/)启动本机服务，在客户端终端设置同一组 `BIGLYBT_PORT` 和 `BIGLYBT_TOKEN`。从本目录执行以下命令。

```sh
go test ./...
go run ./cmd/interop status
go run ./cmd/interop peek "频道名"
```

单元测试无需运行服务。`status` 查看本机状态，`peek` 只查询指定频道，不加入频道。编译其他程序时，可以在其 `go.mod` 中引用本地源码，按实际位置修改相对路径。

```go
require github.com/PBH-BTN/Token-Crowdsourcing-Board/biglybt/go v0.0.0
replace github.com/PBH-BTN/Token-Crowdsourcing-Board/biglybt/go => ../biglybt/go
```

## 二进制读写

```go
package main

import (
    "context"
    "fmt"
    "log"

    bt "github.com/PBH-BTN/Token-Crowdsourcing-Board/biglybt/go"
)

func main() {
    c, err := bt.FromEnv()
    if err != nil { log.Fatal(err) }
    defer c.Close()
    ctx := context.Background()
    state, err := c.Status(ctx)
    if err != nil { log.Fatal(err) }
    if state.Mode != "memory" { log.Fatal("use a memory bridge") }

    key := []byte{0, 255}
    if err := c.DDBPut(ctx, key, [][]byte{{1, 2}, {3, 4}}, false); err != nil {
        log.Fatal(err)
    }
    page, err := c.DDBGet(ctx, key, bt.ReadOptions{Exhaustive: true})
    if err != nil { log.Fatal(err) }
    fmt.Println(page.Values, page.TimedOut)
    if err := c.DDBDelete(ctx, key); err != nil { log.Fatal(err) }
}
```

## 接口

- `New(port, token, timeout)` 接受 `time.Duration`，精度为毫秒。传 0 时超时为 30 秒。每次调用均可通过 `context.Context` 取消等待。写入已提交后，取消等待不保证撤销写入。
- `DDBPut`、`DDBGet`、`DDBLocal`、`DDBStats`、`DDBDelete` 使用原始字节。读取超时时可以同时返回已取得的数据。
- `PeekChat`、`JoinChat`、`ChatInfo`、`SendChat`、`ChatHistory`、`LeaveChat` 操作普通频道。将上一页的 `Cursor` 传给 `HistoryOptions.After`，可通过 `Wait` 等待新消息。
- `ParseInfoHash` 解析 40 位十六进制哈希。`PutRating`、`GetRatings`、`DeleteRating` 管理评分及附言。`PutTags`、`GetTags`、`DeleteTags` 通过 `Related` 与另一种子交换标签。
- `PeekComments`、`JoinComments`、`SendComment`、`CommentHistory`、`LeaveComments` 接受带原始名称的 `Torrent`。同一服务的客户端共享订阅，`Close` 只释放空闲 HTTP 连接。
- 局部参数错误和服务错误可用 `errors.As(err, &target)` 提取，`target` 声明为 `var target *bt.Error`。检查 `Code`、`HTTPStatus` 及 `Message`。网络和上下文错误沿用标准库类型。

完整调用见 [互联样例](cmd/interop/main.go)。字段约束和超时语义见[本机接口](../api.md)。
