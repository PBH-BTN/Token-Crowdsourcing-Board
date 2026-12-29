# Java SDK 与本机服务

`BiglyClient` 是供应用调用的同步客户端。服务端在独立 JVM 中启动 BiglyBT Core，通过上游 `DistributedDatabase` 执行 DDB 操作，通过 azmsgsync 的消息处理器接入聊天网络。评分和关联标签使用相应的 BiglyBT 编码。客户端与本机服务的约定见 [API](../api.md)，节点间格式见 [原理说明](../docs/principles.md)。

## 构建与本地检查

从本目录执行。需要 JDK 17、Python 3.9+、Git。将 `java` 和 `javac` 放在 PATH 中。

```sh
python build.py
java -cp "build/*" org.pbh.bigly.Smoke
```

- 首次构建从 Maven Central 下载 Gson 2.13.2、Commons CLI 1.4，并核对 SHA-256。脚本优先复用 `../../../upstream` 下对应版本的源码，也可用 `BIGLYBT_SOURCES` 指定包含这两个仓库的目录。缺少匹配版本时在 `build/sources` 下获取 [BiglyBT Core](https://github.com/BiglySoftware/BiglyBT/tree/cf85610f8b902c3ee65fb49493ea0b72140353ec/core) 和 [azmsgsync](https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/tree/16237e5b87fcee2408434d8b7f61b9b2ff29bae9)。
- `python build.py --sdk-only` 只构建 Java 客户端。应用的类路径只需 `build/bigly-sdk.jar` 和 `build/gson-2.13.2.jar`。完整服务使用 `build/*`。更新上游依赖时停止服务后运行 `python build.py --rebuild`。
- `Smoke` 只使用隔离的内存服务，检查鉴权、二进制大小限制、DDB 多值分片、评分与标签的实际编码、种子讨论区、消息游标和错误返回。四语言互联使用 [interop](../interop/)。

若要验证真正的双节点传输，可从本目录运行 `python ../localnet/run.py --skip-build`。[隔离测试](../localnet/) 分别在两个 JVM 中初始化上游 UDP DHT、`DDBaseImpl` 和 azmsgsync，通过 `Bridge.loopback` 接入各自的本机服务。两个节点使用临时配置，互为唯一引导联系人。测试比对 DDB 二进制内容、评分和标签，并检查聊天室及种子讨论区收到的消息均来自对端（`mine=false`）。`loopback` 是测试工具注入的运行方式，常驻服务命令不提供该开关。

## 只读现网测试

在允许 UDP 通信的网络上运行以下命令。脚本自行选择回环端口和随机令牌，启动独立节点，请求 `status` 和 `chat.peek`，最后关闭服务。

```sh
java --add-opens java.base/java.net=ALL-UNNAMED -cp "build/*" org.pbh.bigly.LiveSmoke profile
```

`LiveSmoke` 只有收到 `BiglyBT: General: Help` 对端的有效回复才通过。它不会加入房间、获取消息正文、发布内容或执行测试写入。首次初始化需要等待 DHT 引导，普通 HTTP 代理无法替代所需的 UDP 通信。JDK 17 可能报告上游 `System.setSecurityManager` 的弃用警告。测试会保留 `profile/sdk-node` 下的本地身份、配置、日志及路由缓存。仅在停止节点且不再需要该身份时清理此独立目录。

## 启动常驻服务

先为服务和应用设置相同的环境变量。令牌仅在本机共享，每次启动生成新的随机值。PowerShell 可用下列命令。

```powershell
$env:BIGLYBT_PORT = '17981'
$env:BIGLYBT_TOKEN = python -c "import secrets; print(secrets.token_hex(32))"
```

在 POSIX shell 中使用以下命令。

```sh
export BIGLYBT_PORT=17981
export BIGLYBT_TOKEN="$(python -c 'import secrets; print(secrets.token_hex(32))')"
```

在服务终端选择一种启动方式。可先从已配置变量的终端打开继承环境的子终端，供客户端使用。

```sh
# 隔离的读写示例，不连接公网
java -cp "build/*" org.pbh.bigly.Bridge memory

# 连接现网，默认只读。profile 应为专用目录。
java --add-opens java.base/java.net=ALL-UNNAMED -cp "build/*" org.pbh.bigly.Bridge biglybt profile
```

需要实际发布时，在最后一条命令末尾显式追加 `--allow-write`。不要用测试数据操作公共网络。只对公开种子调用评分、标签和评论方法。按 Ctrl+C 正常退出。锁定的配置目录不能同时用于两个进程。节点启动后，DHT 本身会进行路由维护和应答，应用只读模式禁止写入、删除、发言以及会公布成员信息的加入操作。

## 调用示例

在客户端终端运行以下命令。后三条命令使用在 `biglybt/` 下执行 `python interop/run.py` 生成的示例。Windows 可执行文件带 `.exe` 后缀，多配置 CMake 生成器可能将 C++ 程序置于 `cpp/Release`。四个 `status` 都只查询本机服务。

```sh
java -cp "build/*" org.pbh.bigly.Interop status
../interop/build/interop-go status
../interop/build/cargo/debug/examples/interop status
../interop/build/cpp/interop-cpp status
java -cp "build/*" org.pbh.bigly.Interop peek "BiglyBT: General: Help"
```

下例可在内存模式运行，保存为 `Demo.java` 后用 `java -cp "build/*" Demo.java` 执行。

```java
import java.util.List;
import org.pbh.bigly.BiglyClient;

class Demo {
    public static void main(String[] args) {
        var sdk = BiglyClient.fromEnvironment();
        if (!sdk.status().mode().equals("memory")) {
            throw new IllegalStateException("示例只能在内存服务运行");
        }
        var hash = "ab".repeat(20);
        byte[] key = {0, 1, 2};
        sdk.ddbPut(key, new byte[]{-1, 0});
        System.out.println(sdk.ddbGet(key).values().size());
        sdk.ratingPut(hash, 5, "小明", "推荐");
        System.out.println(sdk.ratingGet(hash).average());
        sdk.tagsPut(hash, List.of("音乐"), "cd".repeat(20), "另一份种子", List.of("现场"));
        System.out.println(sdk.tagsGet(hash).tags());
        sdk.chatJoin("本地测试");
        try {
            sdk.chatSend("本地测试", "小明", "你好");
            var first = sdk.chatHistory("本地测试", 0, 100, 1000);
            System.out.println(first.messages());
            System.out.println(sdk.chatHistory("本地测试", first.cursor(), 100, 0));
        } finally {
            sdk.chatLeave("本地测试");
        }
        sdk.commentsJoin(hash, "种子原名");
        try {
            sdk.commentsSend(hash, "种子原名", "小明", "这条是讨论消息");
            System.out.println(sdk.commentsHistory(hash, "种子原名", 0, 100, 1000));
        } finally {
            sdk.commentsLeave(hash, "种子原名");
        }
        sdk.tagsDelete(hash);
        sdk.ratingDelete(hash);
        sdk.ddbDelete(key);
    }
}
```

客户端可在多线程中复用。可用 `new BiglyClient(port, token, timeoutMs)` 调整默认的 30 秒等待。读操作要检查 `timedOut()`，异常可捕获 `BiglyClient.Failure` 并读取 `code()`。调用超时后已经发出的网络请求仍可能完成，请先确认结果再决定是否重试。

聊天室和评论共用同一套订阅。历史接口保留最近 512 条本机收到的普通消息，`cursor` 是本次订阅的本地序号。重新订阅从 0 开始。离开会释放本服务上该频道的共享订阅，不会撤回已经发出的消息。评分附言与种子讨论频道独立，需要分别读取。
