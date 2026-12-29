:BEP: Unassigned
:Title: BiglyBT 种子评级、评论与 RCM 标签共享
:Version: 0.1
:Last-Modified: 29-Dec-2026
:Author: yssite
:Status: Draft
:Type: Informational
:Created: 29-Dec-2026
:Post-History: PBH-BTN/Token-Crowdsourcing-Board #2

摘要
=========================

这份未编号的资料性草案描述 BiglyBT ``cf85610`` 与 azrating ``85232e7`` 已有的
三种数据路径。评级及附评存为 DDB 单值，标签随相关内容关联发布，讨论消息通过
下载房间同步。读者可借此从同一份种子元数据生成所有查找参数。格式参考
`BEP 1 <https://www.bittorrent.org/beps/bep_0001.html>`_ ，无官方标准地位。

公共约定
=========================

定义 ``H`` 为 BiglyBT 的 ``Torrent.getHash()`` 返回的 20 字节。v1 使用 info 字典原始编码的
SHA-1，纯 v2 使用 SHA-256 的前 20 字节。混合种子通常使用 v1，但 BiglyBT 可选择
v2 的有效分支。已经取得 ``getHash()`` 时应直接使用。``HEX(H)`` 是 40 个大写十六进制
ASCII 字符，无分隔符。``||`` 表示拼接字节，不附加换行或零字节。

字典遵循 `BEP 3 <https://www.bittorrent.org/beps/bep_0003.html>`_ 的 bencode。
键按原始字节排序，整数使用规范十进制，文本字段为 UTF-8。字符串长度是字节数。
本文的逻辑键交给 `DDB 或 DHTPlugin <bep-ddb.rst>`_ ，由控制层完成路由哈希。
所选网络必须符合下载设置。元数据下载、禁用社区功能的种子和私有种子应在应用层
明确处理，不应仅凭知道哈希就把其元数据公开。

评级和附评
=========================

逻辑键与内容
-------------------------

::

    ratingKey = H || ASCII(".rating")                 # 20 + 7 字节
    record    = bencode({ "c": comment, "n": nickname, "s": score })

``s`` 为 1 至 5 的整数。``c`` 是附评，可为空。``n`` 是昵称，``c`` 为空时必须编码为
长度 0 的字节串，三个字段都保留。0 分表示本地未评级，上游不会把它作为新的
评分发布，改为零分也不等于网络删除。上游窗口的按键限制属于 UI 行为。
完整 bencode 记录应满足 DDB 单值最多 509 字节的限制。

发布与查询
-------------------------

1. 参考插件在分数、附评或昵称改变后排队。取得下载允许的 DDB 列表后，逐个
   ``createKey(ratingKey)`` ，将键设为 ``FL_ANON`` ，对序列化结果执行单值写。
   多网络请求应对每个网络单独处理完成或超时事件。
2. 按哈希读取时，参考插件在候选 DDB 中优先选 Public，没有则选遍历到的最后一项。
   以高优先级读取，Public 等待 30 秒，其他网络为 60 秒。收集 VALUE_READ，
   到 COMPLETE 或 TIMEOUT 时对已收到的每条记录独立解码。插件 IPC
   ``lookupRatingByHash(networks, hash)`` 返回含 ``ratings`` 列表的字典，
   每项字段为 ``nick, score, comment`` ，没有结果时可返回空引用。
3. 接收端应限制记录大小并验证字段类型。上游把大于 5 的分数截为 5，
   聚合时只计算正分数。严格客户端可拒绝越界数据，并说明区别。用有效评分的算术平均
   表示汇总，同时保留样本数和非空附评数。无结果、无服务和超时应分别表达。
   这组样本无可验证的全局用户总数，昵称也不能用作唯一身份。
4. 独立的自动聊天选项可在下载房间发送 ``Rating: 4`` 或 ``Rating: 4, nice`` 。
   先去掉附评两端的空白，非空才加逗号及空格。消息标志字典含 ``o=1`` 。
   在已发过消息的情形，参考插件等待同步，跳过超过 50 条消息的活跃房间，
   也会跳过本人相同的旧消息。此操作会额外公开聊天身份，应单独选择。
   统计评分只能使用 DDB 记录，否则一条附评可能被重复计数。

种子讨论
=========================

打开种子窗口里的“评论/评级”同时加载上述记录和下载房间。讨论区不要求有评分。
种子文件自身的 ``comment`` 元数据由制种者提供，本地下载备注也有自己的存储，
二者都不向讨论区自动发布。

取原始种子名 ``N`` 时按以下优先级选择，保留空格、大小写和 Unicode 内容。

1. ``TOTorrent.getUTF8Name()`` 。
2. 用 UTF-8 解码 ``TOTorrent.getName()`` 的原始字节。
3. 若前两步未得到名字，回退为插件接口 ``Torrent.getName()`` 。

不要使用用户改过的下载显示名。私有种子和空种子对象在参考实现中没有下载房间键。
其余情况严格采用如下格式，每个引号内的空格都是键的一部分。

::

    room = UTF8("Download: " + N + " {" + HEX(H) + "}")

同一哈希搭配不同的名字会进入不同房间。``BuddyPluginBeta.getChat(download)``
优先尝试下载允许的 Public，若不可用且允许 I2P 才尝试 I2P。按网络和房间键
调用 `MsgSync <bep-msgsync.rst>`_ ，用 ``msg`` 、``nick`` 、可选的 ``pre`` 和
``seq`` 表示讨论内容。普通评论默认 ``f.o=0`` 。使用消息 ID 合并多次查询，
保留发言者公钥、顺序关系和来源标志。仅有 infohash 时可以查询评级和标签，
一般无法准确重建下载房间。

标签共享与交换
=========================

关联方向
-------------------------

Related Content Manager（RCM）将源种子 A 与相关种子 B 配对，
用 A 的哈希查找包含 B 的关联记录。同一条记录可以携带两份标签。

::

    assocKey(A) = UTF8("az:rcm:assoc:" + HEX(H_A))
    assocValue  = bencode(association)
    tags        = (length:u8 utf8[length])+

``m`` 说明 **A** 的标签，``g`` 说明 **B** 的标签。用 A 查其社区标签时应读 ``m`` 。
用 A 查相关内容列表时，可为每个结果 B 显示其 ``g`` 。直接把两字段合并会错配种子。
``az:rcm:size:assoc:<十进制文件大小>`` 用于按大小找相关内容，不是 A 的标签索引。

关联字典
-------------------------

``d`` 、``r`` 及 ``h`` 或 ``t`` 构成上游相关内容解码器所需的基本记录。
下列 ``randA`` 、``randB`` 取各自下载的随机标识，参考实现由本机随机 ID 与下载的
随机种子异或得到。``%`` 沿用 Java 带符号余数的语义。

::

    d  bytes  B 的标题，发送端截至 80 个 Java UTF-16 代码单元
    r  int    abs(randB % 1000)，与标题一起用于本次读取去重
    h  bytes  B 的 20 字节原始哈希
    t  bytes  替代 h 的 tracker 字符串，通常仅在缺 h 时读取
    m  bytes  A 的 tags，存在时参考发布端同时发送 b
    b  int    randA % 100，协助识别自己的标签
    g  bytes  B 的 tags
    s  int    B 的非零总字节数
    p  int    B 的创建时间，Unix 秒整除 3600
    l  int    B 的下载者数，正数时发送
    z  int    B 的做种者数，正数时发送
    v  int    省略表示 0，1 表示使用改进的 scrape 数据
    o  int    B 的网络位掩码，Public=1、I2P=2、Tor=4，默认 1
    k  bytes  tracker 域名摘要串，长度为 4 的倍数
    w  bytes  web seed 域名摘要串，当前发布端通常省略

``k`` 可省。参考实现从 HTTP 或 UDP tracker 中提取域名，跳过原始 IP，
使用小写主机名的末两段，对每个去重后的域名计算 Java ``String.hashCode()`` ，
按大端 32 位拼接，最多八项。该字段用于匹配提示，不能验证来源。

标签字节
-------------------------

1. 参考发布端取已公开的分类和手动下载标签，以 ``Locale.US`` 转小写并去重。
   可另含 ``_i2p_`` 等有代理的非 Public 网络标记，以及 ``_hybrid_`` 或 ``_v2_`` 。
   不应把私有标签或别人发布的候选标签默认再分享。
2. 每个标签最多 20 个 UTF-8 字节。上游先按 Java 字符数缩短，再删除末尾字符
   直至符合字节上限。跨语言实现应在完整 Unicode 字符边界处截断或明确拒绝超长输入。
   每项前写一个无符号长度字节。``m`` 和 ``g`` 分别有 64 字节预算，包含所有长度字节。
   多项时上游会打乱顺序，遇到下一个装不下的标签即停止。无标签则省略字段。
3. 读端依次读取长度及内容。若长度超过 20 或大于剩余字节，停止解析当前字段。
   上游保留此前读出的完整项。接收端应避免将零长度项作为可选标签展示。
   以 ``_`` 开始且以 ``_`` 结束的名称属于内部标记，应与用户标签分开展示。

查询及发布策略
-------------------------

* ``lookupAttributes`` 先可从本地已知的相关内容取标签，再按 ``assocKey(A)``
  查询 DHT。参考参数是 ``FLAG_SINGLE_VALUE`` 、上限 512、30 秒、非充分查找、
  高优先级。每条记录解码 ``m`` ，去重后通知 ``tagFound(tag, network)`` 。
  对管理中的下载，未显式设置且非内部的标签合入 ``AT_SWARM_TAGS`` 。
  用户依然需要自行选择是否把它们变为自己的公开标签。
* Public 查找通常使用公共插件，``rcm.use.bigly.dht`` 可指定只用网络 4 查询。
  支持且优先 I2P 时使用对应网络插件。RCM 会排除实际私有、显式禁止 RCM、
  元数据下载等项目。参考发布端从允许共享的下载中配对，缺少配对时跳过。
* 发布前参考实现先低优先级读取至多 30 项、等待 30 秒。若仍有其他节点没发过的
  自己的标签，阈值 ``T=20`` ，否则 ``T=10`` 。已分散或命中数 ``n>=T`` 时放弃，
  ``n<=T/2`` 时发布，中间区间按 ``1/(n-T/2+1)`` 的概率发布。写入以
  ``FLAG_ANON`` 传递单个关联字典，直接走 DHTPlugin 时总长不超过 512 字节，
  走 DDB 时不超过 509。应避免在未知的 A 和 B 之间制造虚假关联。
* 主题检索 ``tag:`` 是另一条路径。RCM 搜索器向 Bloom 索引加入转义标签的各个前缀，
  候选内容在本地按小写前缀匹配，搜索结果携带 ``g`` 。它不改变按哈希读 ``m`` 的规则。

互操作样例
=========================

以下输入仅用于本地编解码。前两个路由结果是默认 Public 控制层的 SHA-1。
样例文本中的十六进制值要先解码为二进制，``ASCII(...)`` 内部保留原文。

::

    HEX(H_A)       = 000102030405060708090A0B0C0D0E0F10111213
    HEX(ratingKey) = 000102030405060708090A0B0C0D0E0F101112132E726174696E67
    rating route   = e2600e6bc74c04f8fb942038043761bc73a29412
    score=4        = d1:c4:nice1:n2:Li1:si4ee
    score=5        = d1:c0:1:n0:1:si5ee
    room           = Download: demo {000102030405060708090A0B0C0D0E0F10111213}
    assocKey(A)    = az:rcm:assoc:000102030405060708090A0B0C0D0E0F10111213
    assoc route    = e600c707f1f181c50fb04e125a7812759c310a8a
    m = [linux, 科幻]  ->  05 6c696e7578 06 e7a791e5b9bb
    g = [iso]          ->  03 69736f

将上例 ``m`` 、``g`` 分别解为 13 与 4 字节，取 ``H_B`` 为字节 ``0x42`` 重复
20 次。以下片段按顺序直接拼接，得到一条完整的关联值。

::

    ASCII("d1:bi7e1:d4:demo1:g4:") || g ||
    ASCII("1:h20:") || H_B || ASCII("1:m13:") || m ||
    ASCII("1:ri23ee")

读取 A 得到 ``linux`` 与“科幻”，相关条目 B 得到 ``iso`` 。即便 ``m`` 和 ``g``
中有相同的标签，仍应先按归属分组再去重。

兼容性与隐私
=========================

公开标签关联会同时透露 A 与 B 的联系。评级附评、聊天消息、昵称、搜索结果均来自
不受信任的参与者，显示前需要转义，不应自动执行其中的命令或打开链接。聊天中的
镜像文本可被仿写。协议没有跨路径的原子提交、可靠撤回或强制实名机制。

参考实现
=========================

* `有效种子哈希`_ 、`评级键`_ 、`评级编码`_ 、`聚合算法`_ 、`插件查询接口`_ 、
  `按哈希读取`_ 和 `写入与聊天镜像`_ 。
* `打开种子窗口`_ 、`下载房间键`_ 、`下载网络选择`_ 和 `聊天消息来源`_ 。
* `RCM 选择网络`_ 、`候选筛选`_ 、`关联编码`_ 、`发布阈值`_ 、`解码与去重`_ 、
  `属性查询`_ 、`域名摘要`_ 、`公开标签`_ 、`标签编解码`_ 和 `前缀匹配`_ 。

.. _有效种子哈希: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/torrent/impl/TOTorrentImpl.java#L963-L1012
.. _评级键: https://github.com/BiglySoftware/BiglyBT-plugin-azrating/blob/85232e7a64749a11c49acc58a85445d120a609bc/com/aelitis/azureus/plugins/rating/updater/KeyGenUtils.java#L28-L47
.. _评级编码: https://github.com/BiglySoftware/BiglyBT-plugin-azrating/blob/85232e7a64749a11c49acc58a85445d120a609bc/com/aelitis/azureus/plugins/rating/updater/RatingData.java#L31-L103
.. _聚合算法: https://github.com/BiglySoftware/BiglyBT-plugin-azrating/blob/85232e7a64749a11c49acc58a85445d120a609bc/com/aelitis/azureus/plugins/rating/updater/RatingResults.java#L42-L72
.. _插件查询接口: https://github.com/BiglySoftware/BiglyBT-plugin-azrating/blob/85232e7a64749a11c49acc58a85445d120a609bc/com/aelitis/azureus/plugins/rating/RatingPlugin.java#L354-L433
.. _按哈希读取: https://github.com/BiglySoftware/BiglyBT-plugin-azrating/blob/85232e7a64749a11c49acc58a85445d120a609bc/com/aelitis/azureus/plugins/rating/updater/RatingsUpdater.java#L1650-L1742
.. _写入与聊天镜像: https://github.com/BiglySoftware/BiglyBT-plugin-azrating/blob/85232e7a64749a11c49acc58a85445d120a609bc/com/aelitis/azureus/plugins/rating/updater/RatingsUpdater.java#L1909-L2103
.. _打开种子窗口: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/uis/src/com/biglybt/ui/swt/shells/opentorrent/OpenTorrentOptionsWindow.java#L4094-L4309
.. _下载房间键: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/net/buddy/BuddyPluginUtils.java#L647-L684
.. _下载网络选择: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/net/buddy/BuddyPluginBeta.java#L2514-L2554
.. _聊天消息来源: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/plugin/net/buddy/BuddyPluginBeta.java#L98-L115
.. _RCM 选择网络: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentManager.java#L703-L757
.. _候选筛选: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentManager.java#L767-L813
.. _关联编码: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentManager.java#L1246-L1405
.. _发布阈值: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentManager.java#L1458-L1596
.. _解码与去重: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentManager.java#L1837-L1926
.. _属性查询: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentManager.java#L2022-L2185
.. _域名摘要: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentManager.java#L4258-L4347
.. _公开标签: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentManager.java#L4538-L4612
.. _标签编解码: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentManager.java#L4615-L4746
.. _前缀匹配: https://github.com/BiglySoftware/BiglyBT/blob/cf85610f8b902c3ee65fb49493ea0b72140353ec/core/src/com/biglybt/core/content/RelatedContentSearcher.java#L1116-L1140
