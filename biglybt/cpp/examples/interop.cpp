// Test driver for the cross-language scenarios in ../../interop.
#include "biglybt/sdk.hpp"
#include <algorithm>
#include <iostream>
#include <nlohmann/json.hpp>

using namespace biglybt;
using json = nlohmann::json;

void require(bool ok, const std::string &what) {
    if (!ok) throw std::runtime_error("failed check: " + what);
}

bool contains(const Strings &values, const std::string &text) {
    return std::find(values.begin(), values.end(), text) != values.end();
}

bool contains(const History &history, bool mine, const std::string &nick, const std::string &text) {
    return std::any_of(history.messages.begin(), history.messages.end(), [&](const Message &m) {
        return m.mine == mine && m.nick == nick && m.text == text;
    });
}

int main(int argc, char **argv) try {
    const auto client = Client::from_env();
    const auto status = client.status();
    if (argc == 2 && std::string(argv[1]) == "status") {
        std::cout << json{{"mode", status.mode},         {"ready", status.ready},
                          {"writable", status.writable}, {"nodes", status.nodes},
                          {"contacts", status.contacts}, {"rooms", status.rooms}}
                  << '\n';
        return 0;
    }
    require(argc == 3, "expected status, peek <room>, or <action> <writer>");
    std::string action = argv[1], lang = argv[2];
    if (action == "peek") {
        const auto peek = client.peek_chat(lang);
        std::cout << json{{"room", peek.room},
                          {"available", peek.available},
                          {"nodes", peek.nodes},
                          {"participants", peek.participants},
                          {"messages", peek.messages}}
                  << '\n';
        return 0;
    }
    require(status.ready && status.writable && (status.mode == "memory" || status.mode == "loopback"),
            "isolated bridge required");
    const Strings writers{"java", "go", "rust", "cpp"};
    auto writer = std::find(writers.begin(), writers.end(), lang);
    require(writer != writers.end(), "unknown writer");
    auto i = static_cast<std::uint8_t>(writer - writers.begin() + 1);
    InfoHash source{}, target{};
    source.fill(i);
    target.fill(i + 16);
    const Bytes key{0xff, 0, i};
    const std::vector<Bytes> values{{0, i, 0xff}, Bytes(lang.begin(), lang.end())};
    const std::string nick = "sdk-" + lang, room = "SDK 测试 " + lang;
    const Torrent torrent{source, "Torrent " + lang};
    const Rating rating{i + 1, nick, "评分 " + lang};
    const Strings tags{"sdk", lang, "公开"};
    const Related rel{target, "Related " + lang, {"demo"}};
    const bool data_only = action.size() >= 5 && action.substr(action.size() - 5) == "-data";
    if (data_only) action.resize(action.size() - 5);
    require(contains({"join", "write", "read", "cleanup"}, action), "unknown action");
    if (!data_only && action != "cleanup") {
        client.join_chat(room);
        client.join_comments(torrent);
    }
    if (action == "write") {
        client.ddb_put(key, values);
        client.put_rating(source, rating);
        client.put_tags(source, tags, rel);
        if (!data_only) {
            client.send_chat(room, nick, "你好 " + lang);
            client.send_comment(torrent, nick, "评论 " + lang);
        }
        if (status.mode == "memory") {
            require(client.ddb_local(key).values.size() == 2, "local DDB");
            require(!client.ddb_stats(key).stats.empty(), "DDB stats");
        }
    } else if (action == "read") {
        const auto got = client.ddb_get(key, {true, false});
        require(!got.timed_out, "DDB lookup timeout");
        for (const auto &expected : values) {
            require(std::any_of(got.values.begin(), got.values.end(),
                                [&](const Value &v) { return v.value == expected; }),
                    "DDB binary value");
        }
        const auto ratings = client.get_ratings(source);
        require(!ratings.timed_out, "ratings lookup timeout");
        require(std::any_of(ratings.ratings.begin(), ratings.ratings.end(),
                            [&](const Rating &r) {
                                return r.score == rating.score && r.nick == nick &&
                                       r.comment == rating.comment;
                            }),
                "score and review");
        const auto result = client.get_tags(source);
        require(!result.timed_out, "tags lookup timeout");
        for (const auto &tag : tags)
            require(contains(result.tags, tag), "tag " + tag);
        require(std::any_of(result.related.begin(), result.related.end(),
                            [&](const Related &r) {
                                return r.hash == target && r.title == rel.title &&
                                       contains(r.tags, "demo");
                            }),
                "related torrent");
        if (!data_only) {
            require(client.chat_info(room).room == room, "room name");
            const HistoryOptions options{0, 100, std::chrono::seconds(15)};
            const auto chat = client.chat_history(room, options);
            const bool mine = status.mode == "memory";
            require(contains(chat, mine, nick, "你好 " + lang), "chat");
            require(contains(client.comment_history(torrent, options), mine, nick, "评论 " + lang),
                    "comments");
            const auto next = client.chat_history(room, {chat.cursor, 1});
            require(next.messages.empty() && next.cursor == chat.cursor, "history cursor");
            if (!mine) {
                client.leave_chat(room);
                client.leave_comments(torrent);
            }
        }
    } else if (action == "cleanup") {
        client.ddb_delete(key);
        client.delete_rating(source);
        client.delete_tags(source);
        if (!data_only) {
            client.leave_chat(room);
            client.leave_comments(torrent);
        }
    }
    return 0;
} catch (const std::exception &e) {
    std::cerr << e.what() << '\n';
    return 1;
}
