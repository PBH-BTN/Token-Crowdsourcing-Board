#pragma once

#include <array>
#include <chrono>
#include <cstdint>
#include <memory>
#include <stdexcept>
#include <string>
#include <string_view>
#include <vector>

namespace biglybt {

using Bytes = std::vector<std::uint8_t>;
using InfoHash = std::array<std::uint8_t, 20>;
using Strings = std::vector<std::string>;
using Milliseconds = std::chrono::milliseconds;

InfoHash parse_info_hash(std::string_view hex);
std::string to_hex(const InfoHash &hash);

class Error : public std::runtime_error {
public:
    Error(std::string code, const std::string &message, int http_status = 0);
    const std::string code;
    const int http_status;
};

struct Status {
    std::string mode;
    bool ready, writable;
    std::int64_t nodes, contacts, rooms;
};

struct ReadOptions {
    bool exhaustive = false;
    bool high_priority = false;
};

struct Value {
    Bytes value;
    std::int64_t created_ms, version;
};

// Partial results are preserved if the DDB lookup times out.
struct Values {
    std::vector<Value> values;
    bool timed_out, diversified;
};

struct Stat {
    std::int64_t entries, size, reads_per_minute, diversification;
};

struct Stats {
    std::vector<Stat> stats;
    bool timed_out, diversified;
};

struct Room {
    std::string room;
    bool available;
    std::int64_t nodes, participants, messages;
};

struct Message {
    std::int64_t sequence;
    std::string id, nick, text;
    std::int64_t time_ms;
    bool mine;
};

struct History {
    std::vector<Message> messages;
    std::int64_t cursor;
};

struct HistoryOptions {
    std::int64_t after = 0;
    int limit = 100;
    Milliseconds wait{0};
};

// Public discussions use the original torrent name.
struct Torrent {
    InfoHash hash;
    std::string name;
};

struct Rating {
    int score;
    std::string nick, comment;
};

struct Ratings {
    std::vector<Rating> ratings;
    double average;
    bool timed_out;
};

struct Related {
    InfoHash hash;
    std::string title;
    Strings tags;
};

struct Tags {
    Strings tags;
    std::vector<Related> related;
    bool timed_out;
};

// Synchronous, copyable loopback client. Rooms are shared by all clients of
// this bridge. Use leave_chat / leave_comments to release subscriptions.
class Client {
public:
    Client(int port, std::string token, Milliseconds timeout = std::chrono::seconds(30));
    static Client from_env();
    Status status() const;

    void ddb_put(const Bytes &key, const std::vector<Bytes> &values, bool anonymous = false) const;
    Values ddb_get(const Bytes &key, ReadOptions options = {}) const;
    Values ddb_local(const Bytes &key) const;
    Stats ddb_stats(const Bytes &key) const;
    void ddb_delete(const Bytes &key) const;

    Room peek_chat(const std::string &room) const;
    Room join_chat(const std::string &room) const;
    Room chat_info(const std::string &room) const;
    void send_chat(const std::string &room, const std::string &nick, const std::string &text) const;
    History chat_history(const std::string &room, HistoryOptions options = {}) const;
    void leave_chat(const std::string &room) const;

    void put_rating(const InfoHash &hash, const Rating &rating) const;
    Ratings get_ratings(const InfoHash &hash) const;
    void delete_rating(const InfoHash &hash) const;

    void put_tags(const InfoHash &hash, const Strings &tags, const Related &related) const;
    Tags get_tags(const InfoHash &hash) const;
    void delete_tags(const InfoHash &hash) const;

    Room peek_comments(const Torrent &torrent) const;
    Room join_comments(const Torrent &torrent) const;
    void send_comment(const Torrent &torrent, const std::string &nick, const std::string &text) const;
    History comment_history(const Torrent &torrent, HistoryOptions options = {}) const;
    void leave_comments(const Torrent &torrent) const;

private:
    struct Transport;
    std::shared_ptr<const Transport> transport_;
};

} // namespace biglybt
