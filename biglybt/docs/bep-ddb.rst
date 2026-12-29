:BEP: Unassigned
:Title: BiglyBT 分布式数据库与 Azureus DHT 互操作
:Version: 0.1
:Last-Modified: 29-Dec-2026
:Author: yssite
:Status: Draft
:Type: Informational
:Created: 29-Dec-2026
:Post-History: PBH-BTN/Token-Crowdsourcing-Board #2

摘要
=========================

本文按 `BEP 1 <https://www.bittorrent.org/beps/bep_0001.html>`_ 的格式记录现有实现。
编号尚未分配，草案未提交给 BitTorrent 编辑。目标是让实现者能正确构造
Public 网络的 DDB 键值、处理事件、区分两种续传，并读写常用 UDP 帧。
参照版本为 BiglyBT ``cf85610``。下文的“应”仅指此兼容目标。

范围与分层
=========================

应用调用 ``DistributedDatabase`` （下称 DDB）或直接调用 ``DHTPlugin`` 。
DDB 提供逻辑键、单值或多值、异步回调及面向某个节点的传送。
插件选择网络，控制层执行查找，传输层封装 Azureus 自定义的 UDP 二进制包。
`BEP 5 <https://www.bittorrent.org/beps/bep_0005.html>`_ 的 KRPC 请求不能发给这里的节点。
I2P 需要相应的代理插件，本文的 UDP 布局只用于 Public。

选择网络
-------------------------

* 从下载获取 DDB 时，先读取下载允许的网络。Public 使用内置插件，其他名称交给
  ``AEProxyFactory.getPluginDHTProxy`` 。优先 I2P 的配置可在有多选时移除 Public。
  应用应在服务可用、初始化完成后开始请求，不应因代理缺失切换到公共网络。
* 网络号和协议版本是独立字段。默认值为 AZ IPv4 ``0/v54`` 、AZ IPv6 ``3/v54`` 、
  BiglyBT IPv4 ``4/v55`` 。开发网络 ``1`` 默认关闭。内置插件可向多套启用的
  DHT 写入，普通 ``get`` 在 AZ IPv4 与 IPv6 间择优或并发读。不能假定只访问网络 4
  就能取得 Public 的所有数据。
* 初次引导可使用已保存联系人或默认种子 ``dht.biglybt.com:6881`` 、
  ``dht6.biglybt.com:6881`` 。它们提供起始联系人。查找由参与节点完成。
  引导域名解析成功、已导入联系人与收到有效的远端响应应分别记录。

逻辑键与值
=========================

``K`` 是调用者传入的字节串。字符串按 UTF-8 编码，说明文字只在本地日志中使用。
跨语言应用应使用原始字节，禁止反序列化陌生节点的 Java 对象。Public 默认开启
``PR_ENCODE_KEYS`` ，正常路由键为 ``SHA1(K)`` 的 20 字节原始结果。调用 DDB 时传入
``K`` 即可。上层协议自己规定的哈希步骤需先完成。

同一键允许不同发布者各自保存一个当前值。与此独立，DDB 允许一个发布者在一次
``write`` 中传入数组。

* 空数组触发删除。单元素数组直接存该元素，标志基值 ``0x00`` 。DHT 本身的值上限
  为 512 字节，DDB 为分帧保留 3 字节，单个 DDB 元素上限为 509 字节。空字节值在
  底层有删除语义，不宜用来表示有效业务数据。
* 多元素数组的标志基值为 ``0x04`` 。每页使用如下布局，所有长度均为字节数。
  第一页逻辑键 ``K0 = K`` ，后继页 ``K(i+1) = SHA1(Ki)`` 。每页还要各自经过
  控制层的路由编码。页首的 ``more`` 为 1 时继续，为 0 时结束。

::

    page  = more:u8 entry+
    entry = length:u16be bytes[length]

当前 ``DDBaseImpl`` 把 ``used`` 初始化为 1，追加前检查 ``used + len < 510`` 。
因此多值中每个元素最多 **508** 字节，每页最终最多 511 字节，装不下的元素在
下一页重试。应在组页前校验这个更严格的限制。读端必须检查长度字段与剩余字节，
限制页数、总字节数和总时长。并行写各页没有原子性或快照保证，应允许返回不完整结果。

``DistributedDatabaseKey`` 的 ``FL_ANON=1`` 和 ``FL_BRIDGED=2`` 分别映射到
DHT 标志 ``0x10`` 与 ``0x40`` 。当前参考读端用 ``flags == 0x04`` 识别多值页，
为兼容起见多值页只设 ``0x04`` 。匿名单值的读回复把来源联系人地址替换为
``0.0.0.0:0`` ，存储节点仍可见传入数据报的来源。其他 DHT 低位标志包括
``0x01`` 下载中、``0x02`` 做种中、``0x08`` 键统计、``0x20`` 珍贵值。
高于最低字节的优先级等标志仅用于本地调度。

查找、发布与事件
=========================

1. 默认使用异或距离，维护分桶路由表，每桶 ``K=20`` ，分裂参数 4、替换数 5，
   搜索和查找并发参数分别为 5 和 10。由已知近邻出发，向更近的新联系人迭代查询。
   达到结果上限、最接近的一组已响应、候选耗尽或超时后结束。
2. 发布时先在本地记录值和版本，再以 FIND_NODE 查找目标附近的存储节点。
   对每个节点，STORE 必须回送**该节点**给本次发布者的 ``random_id`` ，不能跨节点复用。
   接收端验证后更新自己的映射。重复写入同一发布者的值可能替换旧值。
3. 读取时 FIND_VALUE 命中可返回多个值，否则返回联系人。DDB 默认请求上限 256，
   单个线上请求的数量字段最多 255。``OP_EXHAUSTIVE_READ=1`` 及
   ``OP_PRIORITY_HIGH=2`` 分别请求充分查找及高优先级，两者可按位组合。
   ``getValues`` 仅看本地含缓存的值，不能证明网络可达。
4. 删除本地发布的数据时，先移除本地项，再传播零长度值。有目标列表时只向相应节点发送。
   若本地无此发布，操作仍可能正常结束。删除不赋予清除其他发布者记录的能力。
5. 参考控制层默认原始重发周期为 8 小时，缓存重发为 30 分钟，小型网络的插件设置可改为
   1 小时。非本地值的寿命字段为 0 时采用原始重发周期，显式小时数上限为 72。
   通常另有 ``min(1 小时, 寿命 / 4)`` 宽限。容量、重发、分散和节点离线都会影响可见性。

插件向同一个监听器发送事件，代码是 Java API 约定，无需另发 UDP 字段。

::

    7 OPERATION_STARTS     8 DIVERSIFIED
    1 VALUE_WRITTEN        2 VALUE_READ          3 VALUE_DELETED
    6 KEY_STATS_READ       4 OPERATION_COMPLETE  5 OPERATION_TIMEOUT
   10 LOCAL_CONTACT_CHANGED  (数据库级通知)

一次操作可收到零到多个值。应保留值字节、来源、创建时间和版本，并单独报告超时。
多页写每次 ``put`` 都有自己的完成通知。续读会抑制当前页的结束通知并启动下一次读。
操作完成只表示该实现的本轮调用结束，无全网一致性保证。

分散与统计
-------------------------

分散类型 ``1`` 为无分散，``2`` 为高频，``3`` 为容量。对已编码的父键 ``P`` ，子键为
``SHA1(P || u8(i))`` ，``i`` 在 0 到 9 之间。高频分散向十个子键发布，读时任选一个。
容量分散固定选两个位置发布，普通读随机选两个，充分读尝试全部。实现会缓存分散信息，
并在特定充分查找路径包含原键。使用插件时应交由它处理递归和深度限制。

``readKeyStats`` 使用 FIND_VALUE 的 ``0x08`` 标志，只从同标志的值解码统计数据。
当前正文为 ``version:u8=0, entryCount:i32, sizeBytes:i32, readsPerMinute:i32, type:u8`` 。
各节点统计只描述各自存储情况，不能相加当作全网发布者数量。

公共 UDP 布局
=========================

以下给出版本 51 至 54 的主要路径及版本 55 的附加字段。所有定长整数为大端，
``u`` 是无符号，``i`` 是有符号。``B8`` 与 ``B16`` 使用一个或两个字节的无符号长度前缀，
``L8(X)`` 与 ``L16(X)`` 使用同宽度的**元素数**前缀。布尔量为单字节 0 或 1。
长度前缀宽度按字段允许的最大值决定，不能依样本大小改变。参考协议以 1400 字节
作为 UDP 分包预算。下列 ``[字段]@N`` 仅在协议版本大于或等于 N 时出现。

::

    address     = ip:B8 port:u16                    # IPv4 4 字节或 IPv6 16 字节
    contact     = type:u8=1 peerVersion:u8 address
    request     = connection:u64 action:u32 transaction:u32
                  version:u8 vendor:u8 network:u32 localMaxVersion:u8
                  address instance:u32 timeMs:i64 flags:u8 [flags2:u8]@53 body
    reply       = action:u32 transaction:u32 connection:u64
                  version:u8 vendor:u8 network:u32 instance:u32
                  flags:u8 [flags2:u8]@53 [processingMs:u16]@54 body
    value       = version:i32 createdMs:i64 payload:B16 origin:contact
                  flags:u8 lifetimeHours:u8 replication:u8
    positions   = L8(type:u8 data:B8)
    altRequests = L8(network:u8 count:u8)             # 最多 16 项
    altContacts = L8(network:u8 version:u8 age:u16 properties:B16)

连接号最高位置 1，回复回显连接号和事务号。``instance`` 标识发包方此次运行。
``version`` 取双方可支持的较低版本，``localMaxVersion`` 单列本机能力。默认厂商号 0，
通用 ``flags`` 的 bit 0 表示休眠。请求时间与值创建时间以 Unix 毫秒计，参考实现对
传递中的创建时间补偿时钟偏移。``replication=0xff`` 表示默认，否则低四位为复制因子，
高四位为复制频率小时数。``positions`` 可为空，``altContacts.properties`` 是 bencode 字典。

由 ``contact`` 推导节点 ID 时，版本至少 50 的 IPv4 使用以下约定。
``a,b,c,d`` 是地址的四个无符号字节，``p`` 为 UDP 端口，计算使用足够宽的整数。

::

    x = p % 5
    x = ((d << 8)  | x) % 50
    x = ((c << 16) | x) % 2500
    x = (a << 32) | (b << 24) | x
    nodeID = SHA1(ASCII(decimal(x)))

IPv6 使用 ``SHA1(ASCII(InetAddress.getHostAddress() + ":" + decimal(p % 8)))`` ，
地址文本应匹配 Java 的表示。节点 ID 与业务键的派生规则不同。

按动作号选择正文
-------------------------

::

    1024 PING        altRequests@52
    1025 PING_OK     positions altContacts@52
    1028 FIND_NODE   target:B8 status:u32 estimatedSize:u32
    1029 NODE_OK     random_id:u32 status:u32 estimatedSize:u32 positions L16(contact)
    1030 FIND_VALUE  target:B8 flags:u8 maxValues:u8
    1031 VALUE_OK    more:u8 hit:u8
                     if hit:    diversification:u8 L16(value)
                     otherwise: L16(contact) positions
    1026 STORE       random_id:u32 L8(key:B8) L8(L16(value))
    1027 STORE_OK    diversificationByKey:B8
    1032 ERROR       errorCode:u32
                     if 1: observedAddress:address
                     if 2: blockRequest:B8 signature:B16
    1035 DATA        kind:u8 transferKey:B8 requestKey:B8
                     offset:i32 length:i32 total:i32 data:B16

FIND 的 ``target`` 最大 64 字节，一般为 20 字节。STORE 两个列表的长度必须相同，
同下标的键和值集合一一对应。VALUE_OK 的 ``more`` 表示还有同一 RPC 的数据报，
它与 DDB 逻辑页的首字节独立。错误 1 表示对方观察到的本机地址与声明不符，
应由传输层按其地址更新流程处理。错误 2 表示键被阻止，停止当前操作并交给上游验证。
统计 RPC 1034/1033、禁用键 RPC 1036/1037、缓存查询 1038/1039 属管理和维护路径，
具体版本分支见 `包类型表`_ 。

仅网络 4 且版本至少 55 时，PING、PING_OK、FIND_NODE、STORE_OK 末尾扩展上传统计。
``0xff`` 表示无统计，``0x02`` 后跟两个 IEEE 754 单精度数，再按接收、发送顺序各带
一个 ``L8(country:2 bytes, average:float32)`` 。实际统计只有在参考实现启用相应功能时发送，
解析须按 `统计扩展`_ 检查类型与剩余长度。

直接传送
-------------------------

DATA 的两种方向均使用请求头。``transferKey`` 最长 64 字节，用于分派处理器。
``requestKey`` 最长 255 字节，标识请求。``kind=0,1,2,3`` 依次为读请求、读回复、
写请求与写确认。读请求以 ``offset=0,length=0`` 请求全部，读回复和写请求携带分片。
接收端按连接号、对端、键及偏移重组，仅在覆盖完整范围后交付，丢失区段可重读。
写确认的偏移和长度标记已收到的范围，确认整段时偏移为 0、长度为总长。

``writeReadTransfer`` 使用随机 20 字节请求键关联一次调用，回复可由反向写传回。
已协商 ``disable_call_acks`` 的小请求可省去独立写确认。DDB 通用传送类型的处理器键
使用映射后的兼容类名做 SHA-1，参见 `传送类型映射`_ 。直接注册 DHT 处理器的
`聊天协议 <bep-msgsync.rst>`_ 另有房间键规则。

互操作样例
=========================

以下十六进制示例用于本地核对，空格不传输。

::

    K = UTF8("abc") = 61 62 63
    route(K)       = a9993e364706816aba3e25717850c26c9cd0d89d
    route(K1)      = 0d3ced9bec10a777aec23ccc353a8c08a633045e
    values         = [41, 00 ff]
    flags          = 04
    page           = 00 00 01 41 00 02 00 ff
    stats(2,9,3,1) = 00 00000002 00000009 00000003 01

    # 网络 0、版本 54 的示例 PING，文档地址 192.0.2.1，端口 6881
    8000000000000001 00000400 00000002
    36 00 00000000 36 04 c0000201 1ae1
    00000003 0000000000000000 00 00 00

兼容性与隐私
=========================

以上 PING 使用固定事务号、实例和时间以便对照。实际请求应使用实时字段。
不要把传输地址、公开房间名或匿名标志当作身份认证依据。接收网络数据应限制分配、
反序列化深度、待收片数及等待时间。公共试读也会向参与节点暴露请求来源及查询键。
仅在授权范围内发布业务数据，勿用真实公共键做写入测试。

参考实现
=========================

* `网络选择`_ 、`公共插件初始化`_ 、`双栈读取`_ 、`默认参数`_ 和 `路由编码`_ 。
* `DDB 写入`_ 、`DDB 回调`_ 、`值大小`_ 、`删除与传播`_ 、`存储过期`_ 和 `匿名处理`_ 。
* `统计值`_ 、`分散算法`_ 、`节点 ID`_ 、`协议版本`_ 、`请求头`_ 、`回复头`_ 和 `值格式`_ 。
* `DATA 包`_ 、`直接调用`_ 、`传送类型映射`_ 及 `社区功能 <bep-torrent.rst>`_ 。

.. _网络选择: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/pifimpl/local/ddb/DDBaseImpl.java#L94-L157
.. _公共插件初始化: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/dht/DHTPlugin.java#L1052-L1148
.. _双栈读取: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/dht/DHTPlugin.java#L1915-L2105
.. _默认参数: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/control/DHTControl.java#L42-L52
.. _路由编码: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/control/impl/DHTControlImpl.java#L4165-L4193
.. _DDB 写入: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/pifimpl/local/ddb/DDBaseImpl.java#L601-L736
.. _DDB 回调: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/pifimpl/local/ddb/DDBaseImpl.java#L1230-L1378
.. _值大小: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/pifimpl/local/ddb/DDBaseValueImpl.java#L44-L46
.. _删除与传播: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/control/impl/DHTControlImpl.java#L2274-L2319
.. _存储过期: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/db/impl/DHTDBImpl.java#L1689-L1728
.. _匿名处理: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/control/impl/DHTControlImpl.java#L5085-L5102
.. _统计值: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/dht/impl/DHTPluginStorageManager.java#L630-L658
.. _分散算法: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/dht/impl/DHTPluginStorageManager.java#L1984-L2104
.. _节点 ID: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/transport/udp/impl/DHTUDPUtils.java#L69-L158
.. _协议版本: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/transport/udp/DHTTransportUDP.java#L98-L143
.. _包类型表: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/transport/udp/impl/DHTUDPPacketHelper.java#L40-L60
.. _请求头: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/transport/udp/impl/DHTUDPPacketRequest.java#L189-L237
.. _回复头: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/transport/udp/impl/DHTUDPPacketReply.java#L247-L299
.. _值格式: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/transport/udp/impl/DHTUDPUtils.java#L662-L702
.. _统计扩展: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/transport/udp/impl/DHTUDPUtils.java#L1538-L1795
.. _DATA 包: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/transport/udp/impl/DHTUDPPacketData.java#L103-L135
.. _直接调用: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/transport/util/DHTTransferHandler.java#L1026-L1153
.. _传送类型映射: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/pifimpl/local/ddb/DDBaseHelpers.java#L144-L180
