# C++ SDK

需要 CMake 3.18 及支持 C++17 的编译器。构建优先使用已安装的 `nlohmann_json` 和 `httplib`，缺少时由 CMake 下载并校验固定版本。按 [Java 说明](../java/)启动本机服务，在客户端终端设置相同的 `BIGLYBT_PORT` 和 `BIGLYBT_TOKEN`。

从本目录构建。单元测试不需要服务。

```sh
cmake -S . -B build
cmake --build build --config Release
cd build
ctest -C Release --output-on-failure
./interop-cpp status
./interop-cpp peek "频道名"
```

Windows 使用 MinGW 时可在配置命令加 `-G "MinGW Makefiles"`。Visual Studio 等多配置生成器将程序放在 `Release/interop-cpp.exe`。`status` 只读服务状态，`peek` 不加入频道。需离线构建时，将 `FETCHCONTENT_SOURCE_DIR_NLOHMANN_JSON` 和 `FETCHCONTENT_SOURCE_DIR_HTTPLIB` 两个 CMake 变量设为各自解包后的源码目录。

已有 CMake 工程可按实际位置引入目标。公开头文件仅依赖标准库。

```cmake
add_subdirectory(../biglybt/cpp sdk-build)
target_link_libraries(my_app PRIVATE biglybt::sdk)
```

## 评分与标签

```cpp
#include <biglybt/sdk.hpp>
#include <iostream>

int main() try {
    auto c = biglybt::Client::from_env();
    if (c.status().mode != "memory") return 0;
    auto hash = biglybt::parse_info_hash("0123456789abcdef0123456789abcdef01234567");
    biglybt::InfoHash other{};
    other.fill(0x20);
    c.put_rating(hash, {4, "reader", "Useful"});
    c.put_tags(hash, {"guide"}, {other, "Related guide", {"demo"}});
    auto ratings = c.get_ratings(hash);
    auto tags = c.get_tags(hash);
    std::cout << ratings.average << " " << tags.related.size() << '\n';
    c.delete_tags(hash);
    c.delete_rating(hash);
} catch (const biglybt::Error &e) {
    std::cerr << e.http_status << " " << e.what() << '\n';
    return 1;
}
```

## 接口

- `Client(port, token, timeout)` 的超时使用 `std::chrono::milliseconds`，默认 30 秒。输入文本使用 UTF-8。`biglybt::Error` 提供错误码 `code` 与状态 `http_status`。本地参数或传输错误的 HTTP 状态为 0。
- `ddb_put`、`ddb_get`、`ddb_local`、`ddb_stats`、`ddb_delete` 传递原始 `Bytes`。网络读取后要检查 `timed_out`，保留超时前已到达的数据。
- `peek_chat`、`join_chat`、`chat_info`、`send_chat`、`chat_history`、`leave_chat` 按频道名工作。将 `History::cursor` 传给下一次调用的 `HistoryOptions::after`，`wait` 指定等待时长。
- `peek_comments`、`join_comments`、`send_comment`、`comment_history`、`leave_comments` 接受 `Torrent{hash, name}`，名称必须使用原始种子名。订阅由本机服务持有，销毁客户端不会退出房间。

完整调用见 [interop.cpp](examples/interop.cpp)，字段说明见[本机接口](../api.md)。
