#include "biglybt/sdk.hpp"

#include <algorithm>
#include <charconv>
#include <cstdlib>
#include <utility>

#include <httplib.h>
#include <nlohmann/json.hpp>

namespace biglybt {
using json = nlohmann::json;

Error::Error(std::string code, const std::string &message, int status)
    : std::runtime_error(code + ": " + message), code(std::move(code)), http_status(status) {}

InfoHash parse_info_hash(std::string_view hex) {
    InfoHash result{};
    if (hex.size() != result.size() * 2) {
        throw Error("INVALID_ARGUMENT", "expected 40 hex characters");
    }
    const char *p = hex.data();
    for (auto &byte : result) {
        const auto parsed = std::from_chars(p, p + 2, byte, 16);
        if (parsed.ec != std::errc{} || parsed.ptr != p + 2) {
            throw Error("INVALID_ARGUMENT", "invalid hexadecimal infohash");
        }
        p += 2;
    }
    return result;
}

std::string to_hex(const InfoHash &hash) {
    constexpr char digits[] = "0123456789abcdef";
    std::string text;
    for (auto byte : hash) {
        text += digits[byte >> 4];
        text += digits[byte & 15];
    }
    return text;
}

namespace {
constexpr std::string_view alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

std::string encode(const Bytes &bytes) {
    std::string text;
    text.reserve((bytes.size() + 2) / 3 * 4);
    for (std::size_t i = 0; i < bytes.size(); i += 3) {
        auto left = bytes.size() - i;
        auto block =
            (bytes[i] << 16) | (left > 1 ? bytes[i + 1] << 8 : 0) | (left > 2 ? bytes[i + 2] : 0);
        text += alphabet[block >> 18];
        text += alphabet[(block >> 12) & 63];
        text += left > 1 ? alphabet[(block >> 6) & 63] : '=';
        text += left > 2 ? alphabet[block & 63] : '=';
    }
    return text;
}

Bytes decode(std::string_view text) {
    Bytes bytes;
    std::uint32_t buffer = 0;
    unsigned bits = 0;
    for (auto ch : text) {
        if (ch == '=') break;
        auto digit = alphabet.find(ch);
        if (digit == std::string_view::npos) throw Error("PROTOCOL", "invalid Base64 value");
        buffer = (buffer << 6) | static_cast<std::uint32_t>(digit);
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            bytes.push_back(static_cast<std::uint8_t>(buffer >> bits));
        }
    }
    // The bridge requires canonical padded Base64, including zero trailing bits.
    if (encode(bytes) != text) throw Error("PROTOCOL", "invalid Base64 padding");
    return bytes;
}

std::string encode_key(const Bytes &key) {
    if (key.empty() || key.size() > 4096) throw Error("INVALID_ARGUMENT", "key must be 1..4096 bytes");
    return encode(key);
}

json discussion(const Torrent &t) { return {{"hash", to_hex(t.hash)}, {"name", t.name}}; }
} // namespace

void from_json(const json &j, Status &s) {
    s = {j.at("mode"), j.at("ready"), j.at("writable"), j.at("nodes"), j.at("contacts"), j.at("rooms")};
}
void from_json(const json &j, Value &v) {
    v = {decode(j.at("value").get<std::string>()), j.at("createdMs"), j.at("version")};
}
void from_json(const json &j, Values &v) {
    v = {j.at("values").get<std::vector<Value>>(), j.at("timedOut"), j.at("diversified")};
}
void from_json(const json &j, Stat &s) {
    s = {j.at("entries"), j.at("size"), j.at("readsPerMinute"), j.at("diversification")};
}
void from_json(const json &j, Stats &s) {
    s = {j.at("stats").get<std::vector<Stat>>(), j.at("timedOut"), j.at("diversified")};
}
void from_json(const json &j, Room &r) {
    r = {j.at("room"), j.at("available"), j.at("nodes"), j.at("participants"), j.at("messages")};
}
void from_json(const json &j, Message &m) {
    m = {j.at("sequence"), j.at("id"), j.at("nick"), j.at("text"), j.at("timeMs"), j.at("mine")};
}
void from_json(const json &j, History &h) {
    h = {j.at("messages").get<std::vector<Message>>(), j.at("cursor")};
}
void from_json(const json &j, Rating &r) { r = {j.at("score"), j.at("nick"), j.at("comment")}; }
void from_json(const json &j, Ratings &r) {
    r = {j.at("ratings").get<std::vector<Rating>>(), j.at("average"), j.at("timedOut")};
}
void from_json(const json &j, Related &r) {
    r = {parse_info_hash(j.at("hash").get<std::string>()), j.at("title"), j.at("tags").get<Strings>()};
}
void from_json(const json &j, Tags &t) {
    t = {j.at("tags").get<Strings>(), j.at("related").get<std::vector<Related>>(), j.at("timedOut")};
}

struct Client::Transport {
    int port;
    std::string token;
    Milliseconds timeout;

    template <typename T> T call(const std::string &method, json args) const {
        args["timeoutMs"] = timeout.count();
        httplib::Client http("127.0.0.1", port);
        const auto deadline = timeout + std::chrono::seconds(5);
        http.set_follow_location(false);
        http.set_connection_timeout(deadline);
        http.set_read_timeout(deadline);
        http.set_write_timeout(deadline);
        http.set_max_timeout(deadline);

        httplib::Request req;
        req.method = "POST";
        req.path = "/v1/" + method;
        req.set_header("Authorization", "Bearer " + token);
        req.set_header("Content-Type", "application/json");
        try {
            req.body = args.dump();
        } catch (const json::exception &e) {
            throw Error("INVALID_ARGUMENT", e.what());
        }

        std::string body;
        req.content_receiver = [&](const char *buf, std::size_t len, std::uint64_t, std::uint64_t) {
            if (len > (16u << 20) - body.size()) return false;
            body.append(buf, len);
            return true;
        };
        const auto reply = http.send(req);
        if (!reply) throw Error("TRANSPORT", httplib::to_string(reply.error()));
        const int status = reply->status;
        try {
            const auto envelope = json::parse(body);
            if (envelope.contains("error")) {
                const auto &error = envelope.at("error");
                throw Error(error.at("code"), error.at("message"), status);
            }
            if (status != 200) throw Error("PROTOCOL", "expected HTTP 200", status);
            return envelope.at("result").get<T>();
        } catch (const json::exception &e) {
            throw Error("PROTOCOL", e.what(), status);
        }
    }

    void change(const std::string &method, json args) const {
        const auto ack = call<json>(method, std::move(args));
        if (!ack.contains("ok") || ack.at("ok") != true) {
            throw Error("PROTOCOL", "missing acknowledgement");
        }
    }

    History history(const std::string &method, json args, HistoryOptions opts) const {
        if (opts.after < 0 || opts.limit < 1 || opts.limit > 512 || opts.wait.count() < 0 ||
            opts.wait > timeout) {
            throw Error("INVALID_ARGUMENT", "invalid history cursor, page size or wait duration");
        }
        args["after"] = opts.after;
        args["limit"] = opts.limit;
        args["waitMs"] = opts.wait.count();
        return call<History>(method, std::move(args));
    }
};

Client::Client(int port, std::string token, Milliseconds timeout) {
    if (port < 1 || port > 65535) throw Error("INVALID_ARGUMENT", "invalid TCP port");
    if (token.size() < 32 ||
        token.find_first_not_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-") !=
            std::string::npos) {
        throw Error("INVALID_ARGUMENT", "invalid bridge token");
    }
    if (timeout.count() < 1 || timeout.count() > 180000) {
        throw Error("INVALID_ARGUMENT", "timeout must be 1..180000 ms");
    }
    transport_ = std::make_shared<Transport>(Transport{port, std::move(token), timeout});
}

Client Client::from_env() {
    const char *p = std::getenv("BIGLYBT_PORT");
    const char *token = std::getenv("BIGLYBT_TOKEN");
    if (!p || !token) throw Error("INVALID_ARGUMENT", "set BIGLYBT_PORT and BIGLYBT_TOKEN");
    int port = 0;
    const auto end = p + std::char_traits<char>::length(p);
    const auto parsed = std::from_chars(p, end, port);
    if (parsed.ec != std::errc{} || parsed.ptr != end) {
        throw Error("INVALID_ARGUMENT", "BIGLYBT_PORT must be a decimal TCP port");
    }
    return Client(port, token);
}

Status Client::status() const { return transport_->call<Status>("status", json::object()); }

void Client::ddb_put(const Bytes &key, const std::vector<Bytes> &values, bool anonymous) const {
    if (values.empty() || values.size() > 64 || (anonymous && values.size() != 1)) {
        throw Error("INVALID_ARGUMENT", "expected 1..64 values, exactly one for anonymous publishing");
    }
    Strings encoded;
    for (const auto &v : values) {
        if (v.empty() || v.size() > (values.size() == 1 ? 509u : 508u)) {
            throw Error("INVALID_ARGUMENT", "invalid DDB value length");
        }
        encoded.push_back(encode(v));
    }
    transport_->change("ddb.put",
                       {{"key", encode_key(key)}, {"values", encoded}, {"anonymous", anonymous}});
}
Values Client::ddb_get(const Bytes &key, ReadOptions opt) const {
    return transport_->call<Values>(
        "ddb.get",
        {{"key", encode_key(key)}, {"exhaustive", opt.exhaustive}, {"highPriority", opt.high_priority}});
}
Values Client::ddb_local(const Bytes &key) const {
    return transport_->call<Values>("ddb.local", {{"key", encode_key(key)}});
}
Stats Client::ddb_stats(const Bytes &key) const {
    return transport_->call<Stats>("ddb.stats", {{"key", encode_key(key)}});
}
void Client::ddb_delete(const Bytes &key) const {
    transport_->change("ddb.delete", {{"key", encode_key(key)}});
}

Room Client::peek_chat(const std::string &room) const {
    return transport_->call<Room>("chat.peek", {{"room", room}});
}
Room Client::join_chat(const std::string &room) const {
    return transport_->call<Room>("chat.join", {{"room", room}});
}
Room Client::chat_info(const std::string &room) const {
    return transport_->call<Room>("chat.info", {{"room", room}});
}
void Client::send_chat(const std::string &room, const std::string &nick, const std::string &text) const {
    transport_->change("chat.send", {{"room", room}, {"nick", nick}, {"text", text}});
}
History Client::chat_history(const std::string &room, HistoryOptions opts) const {
    return transport_->history("chat.history", {{"room", room}}, opts);
}
void Client::leave_chat(const std::string &room) const {
    transport_->change("chat.leave", {{"room", room}});
}

void Client::put_rating(const InfoHash &hash, const Rating &r) const {
    if (r.score < 1 || r.score > 5) throw Error("INVALID_ARGUMENT", "score must be 1..5");
    transport_->change(
        "rating.put",
        {{"hash", to_hex(hash)}, {"score", r.score}, {"nick", r.nick}, {"comment", r.comment}});
}
Ratings Client::get_ratings(const InfoHash &hash) const {
    return transport_->call<Ratings>("rating.get", {{"hash", to_hex(hash)}});
}
void Client::delete_rating(const InfoHash &hash) const {
    transport_->change("rating.delete", {{"hash", to_hex(hash)}});
}

void Client::put_tags(const InfoHash &hash, const Strings &tags, const Related &related) const {
    if (hash == related.hash) throw Error("INVALID_ARGUMENT", "related hash must differ");
    transport_->change("tags.put", {{"hash", to_hex(hash)},
                                    {"tags", tags},
                                    {"relatedHash", to_hex(related.hash)},
                                    {"relatedTitle", related.title},
                                    {"relatedTags", related.tags}});
}
Tags Client::get_tags(const InfoHash &hash) const {
    return transport_->call<Tags>("tags.get", {{"hash", to_hex(hash)}});
}
void Client::delete_tags(const InfoHash &hash) const {
    transport_->change("tags.delete", {{"hash", to_hex(hash)}});
}

Room Client::peek_comments(const Torrent &t) const {
    return transport_->call<Room>("comments.peek", discussion(t));
}
Room Client::join_comments(const Torrent &t) const {
    return transport_->call<Room>("comments.join", discussion(t));
}
void Client::send_comment(const Torrent &t, const std::string &nick, const std::string &text) const {
    auto args = discussion(t);
    args["nick"] = nick;
    args["text"] = text;
    transport_->change("comments.send", std::move(args));
}
History Client::comment_history(const Torrent &t, HistoryOptions opts) const {
    return transport_->history("comments.history", discussion(t), opts);
}
void Client::leave_comments(const Torrent &t) const {
    transport_->change("comments.leave", discussion(t));
}

} // namespace biglybt
