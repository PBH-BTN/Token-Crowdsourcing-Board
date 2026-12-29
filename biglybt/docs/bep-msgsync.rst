:BEP: Unassigned
:Title: BiglyBT 社区聊天与 azmsgsync 消息同步
:Version: 0.1
:Last-Modified: 29-Dec-2026
:Author: yssite
:Status: Draft
:Type: Informational
:Created: 29-Dec-2026
:Post-History: PBH-BTN/Token-Crowdsourcing-Board #2

摘要
=========================

本文按 `BEP 1 <https://www.bittorrent.org/beps/bep_0001.html>`_ 格式记录
BiglyBT ``cf85610`` 与 azmsgsync ``16237e5`` 的公共房间协议，尚无官方编号。
目标是让实现者能定位房间、只读探查、增量同步及解释签名消息。下文的字典采用
`BEP 3 <https://www.bittorrent.org/beps/bep_0003.html>`_ bencode。二进制字段为
原始字节串，``||`` 表示拼接，数组从 0 开始。插件 IPC、MsgSync 同步和
`DHT 传输 <bep-ddb.rst>`_ 各有自己的版本号。

发现与传输
=========================

房间由网络和完整键共同决定。默认社区房间为 ``BiglyBT: General: Help`` ，
测试版房间为 ``BiglyBT: Beta: Chat`` 。若应用更改产品名，需按对应名称生成。
`种子讨论 <bep-torrent.rst>`_ 使用同一协议。Public 由内置 DHT 处理，I2P 需要
相应网络插件，默认使用 ``dchat`` 目标，也可在用户选择共享端点时使用 ``dchat_shared`` 。
两个网络的身份与联系人集合应隔离。

设 ``U`` 为房间键的 UTF-8 字节，严格保留大小写、空格和后缀。SHA1 输出为 20 个原始字节。
监听键 ``L`` 同时用于 DHT 发现和节点间传送。``P`` 是独立的预览处理器键。

::

    base = UTF8("com.vuze.plugins.azmsgsync.MsgSyncHandler")
    L = SHA1(U) XOR SHA1(base)
    P = copy(L)
    P[1] = P[1] XOR 0x01

1. 加入时创建或恢复本机对应该网络及房间的 8 字节随机 UID 和签名密钥对，
   在 DHT 中注册 ``L`` 与 ``P`` 两个直接传送处理器。初始化未完时延后注册。
   上游使用 ``disable_call_acks=true`` 选项。
2. 以 ``L`` 作为逻辑键调用 DHT get，参考参数为单值、32 项、60 秒、
   非充分查找、高优先级。控制层会再计算一次 ``SHA1(L)`` 作为路由键。
   每个可解析的值是 ``bencode({"u": UID})`` ，配合值的来源联系人得到候选节点。
3. 需要登记本机且未分散时，以 ``L`` 写上述 UID 字典，标志为普通单值。
   已分散时上游跳过登记。DHT 记录用于发现节点，消息从节点间的直接传送取得。
   打开完整房间即有可能登记本机，即使始终没有发言。
4. 轮换联系人，通过 ``contact.call(L, encryptedSync, 30000)`` 请求同步。
   此处 ``L`` 是直接传送的处理器键，不能再哈希。每个节点都可主动查询其他节点，
   新消息先入本地窗口，随后通过双向轮询传播。离开时撤销处理器和监听器。
   缓存副本与远端既有登记可能继续存在。

公共房间封装
-------------------------

参考实现使用下列固定参数实现现网兼容。它们是公开算法参数，不能提供房间成员认证。
采用标准密码库实现 AES-CBC 和 ECDSA，不应把房间名视作保密凭据。

::

    tmp = hex("779ab8fde440938d58adf5d4a11be1a8")
    for i in 0 .. len(U)-1:
        tmp[i % 16] = tmp[i % 16] XOR U[i]
    roomKey = SHA1(tmp)[0:16]
    wire = IV[16] || AES-128-CBC(roomKey, IV, pad16(bencode(dictionary)))

每次封装使用新随机 IV。``pad16`` 与 Java ``AES/CBC/PKCS5Padding`` 一致，
补 1 到 16 个字节，每个字节的值等于补齐长度。接收时检查最小长度、16 的倍数、
填充和字典类型，失败则丢弃。这个封装用于预览、同步和相应回复。
DHT 的 UID 登记直接使用 bencode。消息正文还需要独立验签。

只读预览
=========================

预览调用 ``peekMessageHandler`` ，仅初始化键并读取 ``L`` ，不注册本机。
对取得的来源联系人，发起 ``contact.read(P, wire(request), timeout)`` 。
此时 ``wire(request)`` 是 DATA 的 ``requestKey`` 。上游最多同时处理五个联系人，
Public 单次读 10 秒，匿名网络 20 秒。总体 DHT 等待默认 60 秒，可设置超时。

::

    request  = { "k": P, "r": random[16] }
    response = { "t": totalNodes, "l": liveNodes, "e": estimate,
                 "m": messageCount, "s": lastSignature?, "p": lastPublicKey? }

接收方检查 ``k`` 与本机 ``P`` 一致且 ``r`` 存在。``t, l, e, m`` 是整数，
有消息时可带最后一条消息的 ``s,p`` 。预览回复不含消息正文。
插件汇总时以最大的消息数作为 ``m`` ，以所有 ``l`` 与 ``e`` 的最大值作为 ``n`` 。
只有 ``ipc_version`` 而缺少 ``m,n`` 时，应报告没有可用样本。``m=0`` 则表示
取得了空窗口的报告。两者不宜混淆。

同步请求
=========================

MsgSync 当前发送 ``v=5`` ，同步处理器接受 ``v>=4`` 。以下表中带“可选”的字段可省略。
同名字母在不同字典有独立含义，所有时间差均按秒计。

::

    v   int    同步版本
    t   int    0 表示同步请求
    u   bytes  请求者 UID，8 字节
    q   bytes  本轮请求 ID，随机 6 字节
    b   dict   Bloom 过滤器
    r   bytes  Bloom 随机掩码，8 字节
    m   int    本地窗口现有消息数
    p   int    本地累计新增消息计数
    o   int    可选，窗口已满时最老消息的年龄
    z   dict   可选，NAT rendezvous 联系人

接收方用 ``q`` 对近期请求去重，旧请求缺 ``q`` 时回退使用 ``r`` ，重复请求可无回复。
若 ``u`` 等于本机 UID，返回环回状态。其他情况将调用方记为活跃，比较双方消息集合。
当前插件通常保留 128 条消息和至多 128 个删除签名提示，定时器基础间隔 2.5 秒。
同步频率受房间活跃度、休眠状态和网络类型影响，不能据此推断消息必达时间。

Bloom 编码
-------------------------

构造集合时对每个元素复制一份，把前 8 字节依次与 ``r`` 异或，其余部分不改动。
元素包括每条消息的签名、已删除签名的逐字节按位取反结果，以及已知发送者的
``publicKey || UTF8(contactAddress)`` 。地址是 ``getHostAddress() + ":" + port`` ，
未解析的地址使用主机名。这里的 IPv6 文本与 Java 保持一致，不额外加方括号。

过滤器字典有如下字段。``_impl`` 应只按已知格式解释，不能根据网络提供的名称加载代码。

::

    _impl   UTF8(".BloomFilterAddOnly")
    _count  写入条目数
    _max    位数，奇数
    map     ceil(_max / 8) 字节

上游取目标位数 ``n=max(64, 10*元素数+random(0..18))`` ，
``_max=2*floor(n/2)+1`` 。从全零位图开始，为每个元素按如下规则置位。
``i32`` 表示按二补码回绕到带符号 32 位，``rem`` 表示向零截断除法的余数。
候选中途出现误判时，参考实现可改用新的随机值重建，最多 64 次。
若消息集合未变，最多可复用 30 秒的过滤器，``q`` 仍应每次新建。

::

    x = 0x51f7ac81
    for byte in element:
        x = i32(191*x + unsigned(byte))
    for y in [x, x*x, 2*x+51, 3*x+145, 5*x+216]:
        j = abs(rem(i32(y), _max))
        map[floor(j/8)] |= 1 << (j % 8)

查询按相同规则计算五个位并要求全部为 1。对每条本地消息先查掩码签名，
命中表示对方可能已有。再查其按位取反结果，命中表示对方可能已删除。
其余条目是待发候选。若 ``o>0`` 且本条年龄比 ``o`` 大至少 300 秒，参考端跳过它。
版本 4 跳过带控制数据的消息。仅同步普通网络消息，本地错误提示不传播。
Bloom 存在误判，后续不同掩码的轮次可补齐差异。

同步回复
=========================

::

    t   int    1 表示同步回复
    s   int    1 为正常，2 为环回
    m   list   可选，消息字典列表
    z   bytes  可选，gzip(bencode({"m": 消息列表}))
    x   int    可选，本轮因大小预算跳过的消息条数
    n   dict   可选，另一个活动节点 {"u": UID, "c": 联系人字典}

发送端在压缩更小时使用 ``z`` ，否则直接使用 ``m`` 。接收端优先处理 ``m`` ，
缺失时才尝试解压 ``z`` 。两者都没有可表示本轮无新增。限制解压后的字节数、
嵌套深度及条目数量。参考实现每轮限制消息的 ``c`` 和 ``$`` 合计为 4096 字节，
这项预算未计入签名、公钥等其他开销。``x>0`` 时继续安排增量同步，
无需假设后续有固定的页号。

消息字典与校验
-------------------------

::

    u   bytes  消息作者 UID，8 字节
    i   bytes  作者生成的随机消息 ID，8 字节
    c   bytes  聊天内容的原始 bencode 字节，最多 600 字节
    s   bytes  作者的签名
    a   int    消息年龄，单位秒
    h   bytes  转发历史，初始为空
    $   bytes  可选，v5 控制数据
    p   bytes  可选，作者的原始椭圆曲线公钥
    k   dict   可选，作者的联系人

签名输入为 ``u || i || c`` ，带控制数据时在末尾追加 ``$`` 的原始字节。
不要对 ``c`` 重新编码后再验证。参考实现使用 ``CryptoECCUtils`` 的
``prime192v2`` 和 ``SHA1withECDSA`` ，签名是 ASN.1 DER 整数对，公钥是点编码而非
X.509 证书。``a`` 、``h`` 和地址等转发信息不属于签名输入。历史记录在繁忙窗口可向前
添加一段来源地址文本 SHA-1 的前 4 字节并截至 80 字节。消息时间由本机接收时间减去
非负年龄估算，不能作为可信时间戳。

同一发送者在一个回复内通常只在首条候选附 ``p,k`` ，如请求方的过滤器已含
公钥和地址组合则可省略。Public 联系人字典含 ``v`` 协议版本、``p`` UDP 端口以及
``a`` 原始 IP 字节或 ``h`` 主机名。用已知候选公钥或新公钥实际验证签名，
不能把 UID 本身当作身份凭据。验证通过再更新身份缓存并按签名去重，
无法验证的消息不得作为有效发言展示。发现的联系人不应由应用擅自跨网络访问。

聊天内容
=========================

``c`` 内是独立的 bencode 字典。``msg`` 与 ``nick`` 是 UTF-8 字节。可选项包括
``pre`` 前驱消息的公开 ID、``seq`` 顺序号、``f`` 标志字典、``f_pk`` 好友公钥以及
``zo`` 本地时区相对 UTC 的秒数。只有明确选择共享时才应加入身份相关字段。
``600`` 字节限制针对**整个编码后的内容**，不能把它当成文本字符数。

插件 IPC 对外暴露的 ``id`` 是 **签名的前 12 字节** ，和网络消息的 8 字节 ``i``
分开使用。``pre`` 引用前者。第一条消息可无 ``pre,seq`` 。之后参考 UI 回溯最近的普通
消息作为前驱，找最近的正顺序号，补入中间缺少顺序号的普通消息数并再加一。接收端
保留前驱关系，分支或缺项时结合顺序号及估计时间排序，允许延迟到达和并发发言。

::

    f.s    1 表示离开，默认 0
    f.o    来源，0 用户，1 评级，2 求种，3 订阅，4 搜索
    f.f    1 表示覆盖闪烁提示，默认 0
    f.t    1 表示动作消息，默认 0

这些 UI 标志不决定发送权限。管理频道的完整房间名带 ``[pk=BASE32]`` 后缀，
只读频道还带 ``&ro=1`` ，例如 ``room[pk=BASE32&ro=1]`` 。后缀必须参加键派生。
只读频道接收和加载历史时仅接受管理公钥签发的消息。管理控制记录应交给上游处理。

插件接入及兼容性
=========================

* ``getMessageHandler`` 接受 ``network,key,listener`` 并返回 ``handler,pk,mpk,ro,ipc_version`` 。
  反射监听器应提供公开的 ``messageReceived(Map)`` 及 ``chatRequested(Map)`` 方法。
  监听器可能收到历史重放，需去重。本地提示有 ``error`` 字段，不应混作普通消息。
* ``sendMessage`` 传入 ``handler,content`` 。调用返回表示已交给插件，后续才轮询同步。
  插件以 60 秒滑动窗口控制发送频率，应避免重复提交。状态可通过
  ``getStatus`` 查询，包括 ``nodes_live`` 、``req_out_ok`` 、``msg_count`` 和待同步数量。
  结束时调用 ``removeMessageHandler`` 。不要将导出的带私钥配置发给其他人。
* ``t=2,3`` 预留给私聊密钥交换。上游使用父房间中的目标公钥与联系人，
  通过 ``CryptoSTSEngine`` 完成两轮协商。子处理器使用单独的 16 字节随机房间键，
  不向公共 DHT 发布。私聊按其会话参数封装，不能将这里的公共房间封装直接套用。
  本文的互操作范围是社区房间和种子讨论。

本地测试向量
=========================

::

    U (UTF-8)   = BiglyBT: General: Help
    L           = ca96a995fb8c9f0524ee1e0f3100eedd6792e6ed
    P           = ca97a995fb8c9f0524ee1e0f3100eedd6792e6ed
    route(L)    = 3cda744c2f462d39d44ae045ceffb64978c1fa7e
    UID="12345678" 的登记值 = d1:u8:12345678e
    msg="hi", nick="Li" 的 c = d3:msg2:hi4:nick2:Lie
    无新增的正常同步回复明文 = d1:si1e1:ti1ee

    # 单独测试位图编码，输入为已处理过的元素 ASCII("abc")
    _max        = 65
    x           = -288027103
    indices     = 13, 51, 40, 24, 44
    map (hex)   = 002000010011080000

以上固定 UID 仅用于编码示例。现网验证宜优先预览，分开记录 DHT 命中、预览回复和
历史消息同步。UID 登记只能说明发现了候选者。收到通过协议解析的预览回复才能说明
有应答的 MsgSync 节点。完整收发应在隔离网络中验证，避免向公共频道写测试消息。

参考实现
=========================

* `房间常量`_ 、`版本和固定参数`_ 、`键派生及身份`_ 、`网络选择`_ 、`发现登记`_ 与 `封装`_ 。
* `预览服务端`_ 、`预览客户端`_ 、`预览聚合`_ 、`Bloom 元素`_ 、`位图编码`_ 和 `哈希索引`_ 。
* `发送签名`_ 、`验签与接收`_ 、`同步请求`_ 、`增量应答`_ 、`会话管理`_ 和 `消息大小`_ 。
* `密钥与签名算法`_ 、`点编码`_ 、`签名格式`_ 、`联系人字典`_ 、`回调 ID`_ 和 `内容编码`_ 。

.. _房间常量: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/net/buddy/BuddyPluginBeta.java#L85-L115
.. _版本和固定参数: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L108-L172
.. _键派生及身份: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L441-L615
.. _网络选择: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncPlugin.java#L672-L737
.. _发现登记: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L1625-L1754
.. _封装: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L3406-L3465
.. _预览服务端: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L638-L698
.. _预览客户端: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L1352-L1487
.. _预览聚合: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncPlugin.java#L756-L848
.. _Bloom 元素: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L4129-L4291
.. _位图编码: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/util/bloom/impl/BloomFilterAddOnly.java#L33-L90
.. _哈希索引: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/util/bloom/impl/BloomFilterImpl.java#L304-L379
.. _发送签名: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L3110-L3139
.. _验签与接收: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L4295-L4531
.. _同步请求: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L5030-L5238
.. _增量应答: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncHandler.java#L5294-L5732
.. _会话管理: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncPlugin.java#L906-L1013
.. _消息大小: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncMessage.java#L55-L89
.. _密钥与签名算法: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/security/CryptoECCUtils.java#L40-L79
.. _点编码: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/org/gudy/bouncycastle/math/ec/ECPoint.java#L192-L231
.. _签名格式: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/org/gudy/bouncycastle/jce/provider/JDKDSASigner.java#L218-L233
.. _联系人字典: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/dht/transport/udp/impl/DHTTransportUDPImpl.java#L1570-L1594
.. _回调 ID: https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/blob/16237e5b87fcee2408434d8b7f61b9b2ff29bae9/com/vuze/plugins/azmsgsync/MsgSyncPlugin.java#L1025-L1082
.. _内容编码: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/net/buddy/BuddyPluginBeta.java#L5968-L6078
