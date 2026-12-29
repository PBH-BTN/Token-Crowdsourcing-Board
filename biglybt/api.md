# 本机 SDK 接口 v1

四种语言共用一个绑定到 `127.0.0.1` 的本地服务。此接口只用于应用与本机 BiglyBT 实例之间。节点间仍使用上游协议。

## 传输

- 通过环境变量 `BIGLYBT_PORT` 和 `BIGLYBT_TOKEN` 为双方指定端口和令牌。令牌应为每个实例单独生成的至少 32 个随机 ASCII 字符，使用字母、数字、下划线或连字符。
- `POST http://127.0.0.1:<port>/v1/<method>`，携带 `Authorization: Bearer <token>` 与 `Content-Type: application/json`。不经过代理，不跟随重定向。请求体与响应为 UTF-8 JSON 对象。
- 所有请求可含整数 `timeoutMs`，范围 1–180000，默认 30000。客户端 HTTP 超时应多留 5 秒。服务端报超时并不表示已交给节点的操作被撤销。
- 成功为 HTTP 200 和 `{"result":...}`，失败为非 2xx 和 `{"error":{"code":"INVALID_ARGUMENT","message":"..."}}`。错误码包括 `INVALID_ARGUMENT`、`UNAUTHORIZED`、`NOT_FOUND`、`READ_ONLY`、`NOT_READY`、`TIMEOUT`、`INTERNAL`。
- 表中无参数时传 `{}`，可选字段以 `?` 表示，省略时使用默认值。所有 `key`、`values` 数组元素和 `value` 为带填充的标准 Base64。所有 `hash` 和 `relatedHash` 为 40 位十六进制字符串（20 字节 infohash）。时间戳为 Unix 毫秒，整数用有符号 64 位承载。
- `ok` 表示结果对象 `{"ok":true}`，表示已完成本地操作或已提交网络操作，不保证对端持久存储或收到消息。

## 方法

| 方法 | 请求字段 | result |
|---|---|---|
| `status` | 无 | `{mode:string,ready:bool,writable:bool,nodes:int,contacts:int,rooms:int}` |
| `ddb.put` | `key,values:string[],anonymous?:bool` | ok |
| `ddb.get` | `key,exhaustive?:bool,highPriority?:bool` | `{values:Value[],timedOut:bool,diversified:bool}` |
| `ddb.local` | `key` | 同 `ddb.get` |
| `ddb.stats` | `key` | `{stats:Stat[],timedOut:bool,diversified:bool}` |
| `ddb.delete` | `key` | ok |
| `chat.peek` | `room:string` | Room |
| `chat.join` | `room:string` | Room |
| `chat.info` | `room:string` | Room |
| `chat.send` | `room:string,nick:string,text:string` | ok |
| `chat.history` | `room:string,after?:int,limit?:int,waitMs?:int` | History |
| `chat.leave` | `room:string` | ok |
| `rating.put` | `hash,score:int,nick:string,comment:string` | ok |
| `rating.get` | `hash` | `{ratings:Rating[],average:number,timedOut:bool}` |
| `rating.delete` | `hash` | ok |
| `tags.put` | `hash,tags:string[],relatedHash:string,relatedTitle:string,relatedTags?:string[]` | ok |
| `tags.get` | `hash` | `{tags:string[],related:Related[],timedOut:bool}` |
| `tags.delete` | `hash` | ok |
| `comments.peek` | `hash,name:string` | Room |
| `comments.join` | `hash,name:string` | Room |
| `comments.send` | `hash,name:string,nick:string,text:string` | ok |
| `comments.history` | `hash,name:string,after?:int,limit?:int,waitMs?:int` | History |
| `comments.leave` | `hash,name:string` | ok |

| 类型 | 字段 |
|---|---|
| Value | `{value:string,createdMs:int,version:int}` |
| Stat | `{entries:int,size:int,readsPerMinute:int,diversification:int}` |
| Room | `{room:string,available:bool,nodes:int,participants:int,messages:int}` |
| History | `{messages:Message[],cursor:int}` |
| Message | `{sequence:int,id:string,nick:string,text:string,timeMs:int,mine:bool}` |
| Rating | `{score:int,nick:string,comment:string}` |
| Related | `{hash:string,title:string,tags:string[]}` |

## 语义

- `status.mode` 为 `memory`（进程内测试）、`loopback`（注入隔离 DHT 和 azmsgsync）或 `biglybt`（现网）。现网 `nodes` 取各 DHT 规模估算的最大值，`contacts` 为各路由表活跃联系人数之和。隔离模式下这两个规模指标均为 0。`rooms` 是本服务持有的聊天室数。仅凭 ready 为真无法判断网络连通性。
- 现网默认 `writable=false`。禁止 put、delete、send 和 join，返回 HTTP 403 和 `READ_ONLY`。azmsgsync 的 join 会自动向 DHT 公布本节点的频道成员信息，因此只读查询使用 peek。peek 不订阅、不发消息。成功收到节点回复时 `available=true`，nodes 和 messages 为对端估计，participants 置 0。没有收到回复时 available 为 false 或返回 TIMEOUT，不代表频道为空。
- DDB 写入 1–64 个非空值，单值至多 509 字节，多值每个至多 508 字节且不与 anonymous 同时使用。键长度 1–4096 字节。可选布尔值默认 false。删除限当前节点发布的内容。超时的读取可能带部分结果。`ddb.local` 使用上游本地缓存，可能返回封装后的多值原始数据。
- 除 peek 外，房间操作需先加入。相同 room 共享同一订阅，重复加入幂等。加入后可用 info 查询节点是否完成注册及当前窗口大小。发送的消息连同昵称、前序 ID 等字段编码后至多 600 字节。离开会释放该服务的订阅。种子评论区使用原始名称 name，与 `Download: <name> {<大写十六进制哈希>}` 频道共享订阅。
- `mine` 表示消息由本节点身份发出。`sequence` 是本次订阅的本地递增序号，`id` 是不透明字符串。本地最多保留 512 条普通消息。after 默认为 0，返回序号大于 after 的消息，按本地到达顺序排序。limit 为 1–512，默认 100，waitMs 默认 0，最长为 timeoutMs。用返回的 cursor 继续轮询，无新消息时保留传入的 after。重新加入后从 0 开始。
- 评分 1–5。无附言时昵称按 azrating 规则留空。没有评分时平均分为 0。评分操作只写评分键，不会自动把附言发到讨论频道。
- 标签按 RCM 关联记录传播，需指定不同的关联种子及其标题。tags 是当前种子的标签，relatedTags 是关联种子的标签。发布前按上游规则将标签转为小写。每组最多编码 64 字节，每个标签 UTF-8 长度为 1–20 字节，另占 1 字节长度。标题最多 80 个 UTF-16 代码单元。
