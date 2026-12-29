# 隔离双节点互联

在 `biglybt/` 下运行，使用 Python 3、JDK 17，以及首次构建上游代码需要的 Git 和依赖下载。已经运行过 `python java/build.py` 时可加 `--skip-build` 复用 jar。

```sh
python localnet/run.py
```

脚本启动两个 JVM。每个进程使用独立的临时目录、UDP 端口、DHT、azmsgsync 身份和本机 HTTP 服务。端口均绑定 `127.0.0.1`，两个 UDP 端口对 5 取余的结果不同，以保证同一地址上的两个节点 ID 不同。上游版本与 [Java 构建脚本](../java/build.py) 一致。

## 测试如何证明消息经过了网络

[LocalNode.java](LocalNode.java) 在创建 DHT 之前预绑定上游 PRUDP 监听器。两个进程都报告就绪后，仅把对方的回环地址作为种子，等待 DHT 集成并核对 UDP 收包数。测试关闭公共引导和自动补种，不启动桌面客户端。精简的插件宿主提供界面、日志和临时配置接口。路由、值存储、UDP 编解码、DDB 操作、签名和消息同步由上游的 `DHTPluginImpl`、`DDBaseImpl` 和 `MsgSyncPlugin` 执行。

[LocalProbe.java](LocalProbe.java) 在临时目录中生成 256 个字节的样本文件（依次为 `00` 到 `ff`），用上游 `TOTorrentFactory` 创建并重读一份非私有 v1 种子。它用种子的真实哈希及原名验证 SDK 的讨论房间键与 `BuddyPluginUtils.getChatKey` 一致，再用这份种子作为评级、源标签和讨论对象。元数据中的 tracker 地址仅为回环占位符。测试不启动下载或 tracker 通告，也不向公共 DHT 和公共房间写入。

两个 Java SDK 客户端完成以下读写。任一断言失败或子进程异常退出都会导致脚本失败。

| 方向 | 验证内容 |
| --- | --- |
| A → B | 含零字节和 `ff` 的二进制键及多值 |
| B → A | 评分、昵称和 UTF-8 附评 |
| A → B | 当前种子的标签和关联种子的标签分别归属正确 |
| A → B | 在自建频道 `isolated SDK room` 收到社区聊天，昵称和文本一致，`mine=false` |
| B → A | 另一端收到同一名称与哈希对应的种子讨论，`mine=false` |

退出时两个节点分别打印 UDP 收包与 STORE、FIND_VALUE、DATA 计数。计数随定时同步变化。JDK 17 可能打印 BiglyBT 上游使用 `System.setSecurityManager` 的弃用警告。进程结束后脚本移除自己的临时目录。该测试验证回环上的协议通信，公网可达性需要单独验证。

## 供跨语言测试使用

运行 [四语言互联测试](../interop/) 时可使用 `python interop/run.py --loopback`。它通过 `python localnet/run.py --serve --skip-build` 启动两个独立端点，传入以下环境变量。

| 节点 | 本机端口 | 独立随机令牌 |
| --- | --- | --- |
| A | `BIGLYBT_PORT` | `BIGLYBT_TOKEN` |
| B | `BIGLYBT_PORT_B` | `BIGLYBT_TOKEN_B` |

两个 HTTP 服务均启动后输出 `LOCALNET_READY`。向脚本标准输入写入换行或关闭输入即可停止这对节点。令牌格式和各 SDK 请求参数见[本机接口](../api.md)。
