package org.pbh.bigly;

import java.util.Arrays;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Cross-language test vectors. Only status/peek are allowed against the public network. */
public final class Interop {
    private static final List<String> LANGUAGES = List.of("java", "go", "rust", "cpp");
    private final BiglyClient client;
    private final String lang, hash, related, nick, room, name;
    private final int index;
    private final byte[] key;
    private final List<byte[]> values;
    private final List<String> tags;

    private Interop(BiglyClient client, String lang) {
        this.client = client;
        this.lang = lang;
        index = LANGUAGES.indexOf(lang) + 1;
        check(index > 0, "Unsupported writer");
        hash = "%02x".formatted(index).repeat(20);
        related = "%02x".formatted(index + 16).repeat(20);
        nick = "sdk-" + lang;
        room = "SDK 测试 " + lang;
        name = "Torrent " + lang;
        key = new byte[]{-1, 0, (byte) index};
        values = List.of(new byte[]{0, (byte) index, -1}, lang.getBytes(UTF_8));
        tags = List.of("sdk", lang, "公开");
    }

    static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }

    private void join() {
        client.chatJoin(room);
        var joined = client.commentsJoin(hash, name);
        check(joined.room().equals(BiglyClient.commentRoom(hash, name)), "Incorrect torrent room");
    }

    private void write(boolean dataOnly) {
        client.ddbPut(key, values, false);
        client.ratingPut(hash, index + 1, nick, "评分 " + lang);
        client.tagsPut(hash, tags, related, "Related " + lang, List.of("demo"));
        if (!dataOnly) {
            join();
            client.chatSend(room, nick, "你好 " + lang);
            client.commentsSend(hash, name, nick, "评论 " + lang);
        }
    }

    private void read(boolean dataOnly, boolean sameNode) {
        var result = client.ddbGet(key);
        check(!result.timedOut() && values.stream().allMatch(expected ->
            result.values().stream().anyMatch(v -> Arrays.equals(v.value(), expected))), "Binary values");
        var ratings = client.ratingGet(hash);
        check(!ratings.timedOut() && ratings.ratings().contains(
            new BiglyClient.Rating(index + 1, nick, "评分 " + lang)), "Rating");
        var found = client.tagsGet(hash);
        check(!found.timedOut() && found.tags().containsAll(tags), "Tags");
        check(found.related().stream().anyMatch(r -> r.hash().equalsIgnoreCase(related)
            && r.title().equals("Related " + lang) && r.tags().contains("demo")), "Associated tags");
        if (!dataOnly) {
            join();
            check(client.chatHistory(room, 0, 100, 15_000).messages().stream().anyMatch(
                m -> m.mine() == sameNode && m.nick().equals(nick) && m.text().equals("你好 " + lang)), "Chat");
            check(client.commentsHistory(hash, name, 0, 100, 15_000).messages().stream().anyMatch(
                m -> m.mine() == sameNode && m.nick().equals(nick) && m.text().equals("评论 " + lang)), "Comments");
            if (!sameNode) {
                client.chatLeave(room);
                client.commentsLeave(hash, name);
            }
        }
    }

    private void cleanup(boolean dataOnly) {
        client.ddbDelete(key);
        client.ratingDelete(hash);
        client.tagsDelete(hash);
        if (!dataOnly) {
            client.chatLeave(room);
            client.commentsLeave(hash, name);
        }
    }

    public static void main(String[] args) {
        var client = BiglyClient.fromEnvironment();
        var status = client.status();
        if (args.length == 1 && args[0].equals("status")) {
            System.out.println(BiglyClient.JSON.toJson(status));
            return;
        }
        check(args.length == 2, "Expected status, peek <room> or <operation> <writer>");
        if (args[0].equals("peek")) {
            System.out.println(BiglyClient.JSON.toJson(client.chatPeek(args[1])));
            return;
        }
        check(status.ready() && status.writable() && List.of("memory", "loopback").contains(status.mode()),
            "Test writes require an isolated backend");
        var test = new Interop(client, args[1]);
        boolean dataOnly = args[0].endsWith("-data");
        switch (args[0]) {
            case "write", "write-data" -> test.write(dataOnly);
            case "read", "read-data" -> test.read(dataOnly, status.mode().equals("memory"));
            case "cleanup", "cleanup-data" -> test.cleanup(dataOnly);
            case "join" -> test.join();
            default -> throw new IllegalArgumentException("Invalid operation");
        }
        System.out.println("java " + args[0] + " " + args[1] + " ok");
    }
}
