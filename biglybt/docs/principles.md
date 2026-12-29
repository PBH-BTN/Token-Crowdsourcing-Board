# BiglyBT 的去中心化数据库、聊天与种子社区

打开一份种子的“评论/评级”面板，用户会同时看到评分、评分附言和一段可参与的聊天。要复现这个界面，需要从两个地方取数据。BiglyBT 在[打开种子窗口的实现](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/uis/src/com/biglybt/ui/swt/shells/opentorrent/OpenTorrentOptionsWindow.java#L4094-L4309)中先调用 azrating 的 `lookupRatingByHash`，又用 `BuddyPluginUtils.getChatKey` 创建讨论视图。标签发现另走相关内容管理器（Related Content Manager，RCM）。

下表以同一份种子 A 为例。`H` 是 BiglyBT 选定的 20 字节种子哈希，`HEX(H)` 为连续大写十六进制，`N` 为种子的原始名称。`||` 表示字节拼接。

| 用户动作 | 查找入口 | 返回的数据 | 接下来做什么 |
| --- | --- | --- | --- |
| 读写数据库 | 自选二进制键 | 发布者的值、版本、时间以及操作事件 | 检查是否超时，按应用规则解释值 |
| 查看社区 | 网络与完整房间名，如 `BiglyBT: General: Help` | 房间成员的 DHT 登记 | 用预览协议问活跃节点，或加入后同步消息 |
| 查看星级和附评 | `H` 后接 `ASCII(".rating")` | 一个或多个评分字典 | 按正分记录求均值，单独展示非空附评 |
| 查看共享标签 | `az:rcm:assoc:` 加 `HEX(H)` | A 指向其他种子的关联字典 | 读 `m` 看 A 的标签，读 `g` 看关联目标的标签 |
| 参与种子讨论 | `Download: ` 加 `N` 加空格、左花括号、`HEX(H)` 和右花括号 | 该下载房间的消息 | 通过 MsgSync 同步，按消息 ID 去重 |

协议字段、版本和可复算样例见 [DDB 与 UDP](bep-ddb.rst)、[MsgSync](bep-msgsync.rst)、[种子功能](bep-torrent.rst)。这三份文件采用 [BEP 1](https://www.bittorrent.org/beps/bep_0001.html) 的文档格式，是针对现有实现的未编号资料性草案。应用开发者可先看[本机 SDK 接口](../api.md)，其中的 HTTP、JSON、令牌、游标等限定在同一台机器上。

## 1. 一次 DDB 写入如何到达别的节点

### 选对网络，再交给路由层

[DistributedDatabase](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/pif/ddb/DistributedDatabase.java#L37-L158) 是插件 API。[DDBaseImpl](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/pifimpl/local/ddb/DDBaseImpl.java#L94-L157) 读取下载允许的网络，Public 对应内置 DHT，I2P 等其他网络需要相应插件提供 DHT 代理。网络选错时，键和值完全一致也可能找不到数据。只有 I2P 权限的下载不应回退到 Public。

在 Public 内部，BiglyBT 还能并行维护经典 Azureus IPv4、IPv6 和 BiglyBT 专用 IPv4 等多套路由表。[启动代码](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/dht/DHTPlugin.java#L1052-L1148)分别赋予它们不同网络号和协议版本。[插件写入](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/dht/DHTPlugin.java#L1355-L1446)可向多套启用的 DHT 分发，[普通读取](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/dht/DHTPlugin.java#L1915-L2105)关注经典双栈网络的健康度。应用需要遵循对应功能的网络选择。

### 从业务键到存储节点

假设应用传入 UTF-8 的 `abc` 和一段二进制值。DDB 保留这三个键字节。控制层默认对键计算一次 SHA-1，得到 `a9993e364706816aba3e25717850c26c9cd0d89d`。自己先哈希再调用 DDB 会落到另一个位置。见[编码入口](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/pifimpl/local/ddb/DDBaseHelpers.java#L41-L66)与[路由键计算](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/control/impl/DHTControlImpl.java#L4165-L4193)。

1. 节点从保存的联系人或[引导主机](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/util/Constants.java#L57-L59)获得起点。路由表按节点 ID 的异或距离组织。查找从已知近邻出发，逐步询问对目标更近的联系人。[默认桶容量为 20](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/control/DHTControl.java#L42-L52)，[迭代查找](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/control/impl/DHTControlImpl.java#L2383-L2478)会限制并发和候选范围。
2. 写入方先保留本地值，向目标附近的联系人查询 FIND_NODE，取得对方颁发的随机标识，再将它随 STORE 发回同一节点。成功的存储节点持有副本。[UDP 实现](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/transport/udp/impl/DHTTransportUDPImpl.java#L2598-L2642)和[接收端处理](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/control/impl/DHTControlImpl.java#L3321-L3386)体现了这一往返。
3. 另一台机器用相同逻辑键发起 FIND_VALUE。节点可能返回值，也可能返回更合适的联系人。DDB 将陆续收到的结果转换为事件。业务方要区分已经返回部分结果、操作超时、没有命中和服务尚未就绪。
4. 同一发布者可更新自己的值，其他发布者的记录可以共存。删除自己的发布通过[传播零长度值](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/control/impl/DHTControlImpl.java#L2274-L2319)实现。离线副本、缓存、过期与定期重发意味着网络状态会逐渐变化。默认原始重发周期为 8 小时，[存储过期逻辑](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/db/impl/DHTDBImpl.java#L1689-L1728)还会考虑显式寿命和宽限。

### 两个容易混淆的“多值”

不同发布者各放一个评分，读者能收到多条独立的记录。单个发布者也可以在一次调用里放多个值，这时 [DDB 会打包分页](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/pifimpl/local/ddb/DDBaseImpl.java#L610-L736)，每页含续页标记和带长度的元素。DHT 原始值上限为 512 字节，DDB 单值为 509 字节，多值数组中单个元素按当前组页条件最多 508 字节。[接收端](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/pifimpl/local/ddb/DDBaseImpl.java#L1305-L1378)逐项拆包，必要时换键读取下一页。另一个独立机制是一次 UDP 回复包含多个数据报，业务方无需为此改变逻辑键。

高频或容量过大的键可由[分散策略](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/dht/impl/DHTPluginStorageManager.java#L1984-L2104)分流到多个派生键。一次查找只看到部分内容是正常现象。另有点对点传送机制，允许在知道对方联系人和处理器键后直接调用对方处理器。聊天的消息同步使用这种方式，DDB 通用键值写入不承担消息历史存储。

## 2. 房间成员如何彼此找到并补齐消息

[BuddyPluginBeta](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/net/buddy/BuddyPluginBeta.java#L4136-L4176)负责频道、昵称、显示顺序和用户操作。[azmsgsync](https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncPlugin.java#L906-L959)负责消息处理器、发现、签名和同步。默认社区名来自[客户端常量](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/net/buddy/BuddyPluginBeta.java#L85-L92)，它的名字是协议输入。房间名的大小写和空格会影响找到的节点。

**预览**适合只想知道是否有人在线的场景。[预览路径](https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L1352-L1486)先在 DHT 查候选者，再对候选人的预览处理器发读请求。返回的是节点数估计、消息窗口大小和可能存在的最后一条消息签名等摘要。没有收到响应时无法断定房间为空。预览不会以本机 UID 加入房间。

**加入**会恢复或创建当前网络与房间对应的身份，注册处理器，查找并在需要时[公布本机的 8 字节 UID](https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L1625-L1754)。写入一个普通 DHT 值即可让其他节点获得 UID 和来源联系人。因此即使不发言，加入也可能产生网络写入。房间内的所有发言由活跃节点各自保存和转发。

**同步**由参与节点轮流发起。每一轮将已有签名、删除提示和已知公钥与地址组合放入带随机掩码的 [Bloom 过滤器](https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L4129-L4291)。对方据此[挑出可能缺少的消息](https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L5432-L5656)，打包回复，必要时压缩。曾经的重复、误判和乱序会在后续轮次中逐步缓解。上游每个房间使用有限窗口，不能假定新用户能收到全部历史。

**展示**前，插件用发言者公钥验证 UID、消息 ID、内容和可选控制数据的[签名](https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L4374-L4487)。网络内部消息 ID 为 8 字节，提供给 UI 的[公开 ID](https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncPlugin.java#L1061-L1079)取签名前 12 字节。聊天正文的 `pre` 引用公开 ID，`seq` 帮助恢复前后关系。本机 SDK 的 `sequence` 供轮询游标使用，与远端排序号分开。昵称可能重名，收到的时间也可能滞后。

签名识别的是密钥，不能证明现实身份。公共房间的数据封装参数随房间键确定，知道房间名的人都可加入。不要在其中发送需要保密的内容。丢失本机配置也可能丢失原有身份。

## 3. 星级、评分附言与种子讨论分别存在哪里

以 `demo` 为种子名、下列 20 字节为哈希。`H` 在评级键中直接使用二进制，房间名和标签索引则使用十六进制文本。

~~~text
HEX(H)     000102030405060708090A0B0C0D0E0F10111213
评级键 hex  000102030405060708090A0B0C0D0E0F101112132E726174696E67
讨论房间    Download: demo {000102030405060708090A0B0C0D0E0F10111213}
关联键      az:rcm:assoc:000102030405060708090A0B0C0D0E0F10111213
~~~

* 评分插件用 [KeyGenUtils](https://github.com/BiglySoftware/BiglyBT-plugin-azrating/blob/85232e7a64749a11c49acc58a85445d120a609bc/com/aelitis/azureus/plugins/rating/updater/KeyGenUtils.java#L28-L47) 拼接 `.rating`，再用 [RatingData](https://github.com/BiglySoftware/BiglyBT-plugin-azrating/blob/85232e7a64749a11c49acc58a85445d120a609bc/com/aelitis/azureus/plugins/rating/updater/RatingData.java#L31-L103) 编码分数 `s`、昵称 `n` 和附评 `c`。分数为 1 至 5。没有附评时编码空昵称，0 分在本地表示未评级。读取时[按有效记录求平均](https://github.com/BiglySoftware/BiglyBT-plugin-azrating/blob/85232e7a64749a11c49acc58a85445d120a609bc/com/aelitis/azureus/plugins/rating/updater/RatingResults.java#L42-L72)，附评为空的分数也参与计算。
* 讨论键由 [BuddyPluginUtils](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/net/buddy/BuddyPluginUtils.java#L647-L684) 从种子自己的 UTF-8 名称和哈希构造。用户重命名后的下载显示名不会改变房间。私有种子不生成该键。知道哈希却缺少原名时，仍可查评分，无法仅凭哈希确定房间。
* 评分插件[可额外发送一条带来源标志的聊天消息](https://github.com/BiglySoftware/BiglyBT-plugin-azrating/blob/85232e7a64749a11c49acc58a85445d120a609bc/com/aelitis/azureus/plugins/rating/updater/RatingsUpdater.java#L1959-L2056)，例如 `Rating: 4, nice`。统计评分时读 DDB 即可。把这类镜像文本再当作一条评分会重复计数。普通讨论无须打分，也不修改种子文件自身的 `comment` 字段或用户的本地备注。

## 4. 标签怎样随关联内容传播

假设 Alice 允许公开两个下载的标签，A 带 `linux`，B 带 `iso`。RCM 选择 A 作为源、B 作为目标，把一份关联字典写到 A 的键下。Bob 从 A 看社区标签时取得 `m = [linux]`，从 A 看相关推荐时看见 B 和 `g = [iso]`。只知道 B 的哈希则不能由这条 A → B 记录直接反向找到 A。

[发布端](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentManager.java#L1246-L1405)将 B 的标题、哈希、随机识别数与可选的大小、发布日期、做种情况等放在同一字典中。它只选择允许公开的分类与手动标签，并可能加入网络或种子版本的内部标记。每个标签先转为小写，按“一个长度字节加 UTF-8 字节”连续打包，[每项至多 20 字节，每组至多 64 字节](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentManager.java#L4615-L4746)。发布前还要查看现有记录，避免对已经分散或热门的键反复写入。

[属性查找](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentManager.java#L2022-L2185)合并本地已知结果和网络标签。去除重复项后，部分发现结果保存为 `AT_SWARM_TAGS`，可在[群体标签视图](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/tag/impl/TagTypeSwarmTag.java#L41-L78)使用。候选标签不会自动成为用户公开分享的手动标签。`tag:` 搜索另有[前缀匹配](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentSearcher.java#L1116-L1140)路径。

公开关联会透露两个下载间的联系。DHT 的 `FLAG_ANON` 仅让[查找回复中的来源地址被替换](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/control/impl/DHTControlImpl.java#L5085-L5102)，无法隐藏所有传输来源或业务内容。应用应让用户选择要分享的标签和关联种子，保留对私有下载及允许网络的限制。

## 5. 源码版本与插件边界

以下链接固定到本次调查的提交，可用于核对不同版本的行为。

| 仓库与版本 | 和本题的关系 |
| --- | --- |
| [BiglyBT cf85610](https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/pifimpl/local/ddb/DDBaseImpl.java#L94-L157) | 主仓库提供内置 DHT、DDB、RCM、Buddy 聊天与种子窗口 |
| [azmsgsync 16237e5](https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncPlugin.java#L672-L737) | 按网络取得 DHT，处理房间预览和消息同步 |
| [azrating 85232e7](https://github.com/BiglySoftware/BiglyBT-plugin-azrating/blob/85232e7a64749a11c49acc58a85445d120a609bc/com/aelitis/azureus/plugins/rating/updater/RatingsUpdater.java#L2058-L2103) | 发布评分、附评和可选聊天镜像 |
| [mlDHT 6fca585](https://github.com/BiglySoftware/BiglyBT-plugin-mlDHT/blob/6fca58501e3af72ed5d3265d5aaa7b81f7695900/src/lbms/plugins/mldht/azureus/MlDHTPlugin.java#L155-L237) | Mainline DHT，使用另一套协议。仅实现 [BEP 5](https://www.bittorrent.org/beps/bep_0005.html) 的查询无法读取上述 DDB 值 |
| [azutp 02085b6](https://github.com/BiglySoftware/BiglyBT-plugin-azutp/blob/02085b628b1d95aaccb320f9f59e6c3855cb4400/com/vuze/client/plugins/utp/UTPPlugin.java#L124-L146) | 管理 uTP 连接。MsgSync 直接调用 DHT 的传送处理器 |
| [aznettorbrowser 1ca0629](https://github.com/BiglySoftware/BiglyBT-plugin-aznettorbrowser/blob/1ca06296c6cf27fdaa181d7d282a4302d040e990/org/parg/azureus/plugins/networks/torbrowser/TorBrowserPlugin.java#L161-L194) | 启动 Tor 浏览器。匿名聊天的 I2P 目标由其他插件提供 |

## 如何看待互联结果

同一台机器上的四个客户端能相互读写，表明本机接口和编解码一致。两个独立 DHT 节点互读，才能进一步验证数据经过上游路由与存储层。连接现网时还需区分导入联系人、收到远端 DHT 响应、收到 MsgSync 预览回复和成功同步聊天内容。每一级证据回答不同的问题。公共网络优先做预览，发送和发布则在隔离节点上验证。
