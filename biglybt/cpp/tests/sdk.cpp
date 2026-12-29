#include "biglybt/sdk.hpp"
#include <iostream>
#include <utility>

template <typename F> void expect_invalid(F operation) {
    try {
        operation();
    } catch (const biglybt::Error &e) {
        if (e.code == "INVALID_ARGUMENT" && !e.http_status) return;
        throw;
    }
    throw std::runtime_error("invalid argument accepted");
}

int main() try {
    using namespace biglybt;
    const auto hash = parse_info_hash("0123456789ABCDEF0123456789ABCDEF01234567");
    if (to_hex(hash) != "0123456789abcdef0123456789abcdef01234567") return 1;
    expect_invalid([] { parse_info_hash("0123"); });
    expect_invalid([] { Client(1, "short"); });
    Client c(1, std::string(32, 'a'));
    expect_invalid([&] { c.ddb_put({1}, {Bytes(509), {2}}); });
    expect_invalid([&] { c.put_tags(hash, {"sdk"}, {hash, "itself", {}}); });
    expect_invalid([&] { c.chat_history("room", {-1, 10}); });
    return 0;
} catch (const std::exception &e) {
    std::cerr << e.what() << '\n';
    return 1;
}
