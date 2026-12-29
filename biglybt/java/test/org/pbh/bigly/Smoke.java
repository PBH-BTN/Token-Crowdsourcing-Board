package org.pbh.bigly;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.pbh.bigly.Interop.check;

/** Focused contract and codec checks. No live BiglyBT node or external traffic. */
public final class Smoke {
    private static void expect(String code, Runnable call) {
        try {
            call.run();
            throw new AssertionError("Expected " + code);
        } catch (BiglyClient.Failure e) {
            check(code.equals(e.code()), "Unexpected error: " + e.code());
        }
    }

    public static void main(String[] args) throws Exception {
        String token = UUID.randomUUID().toString();
        try (var bridge = Bridge.memory(0, token)) {
            var sdk = new BiglyClient(bridge.port(), token);
            var other = new BiglyClient(bridge.port(), token);
            expect("UNAUTHORIZED", new BiglyClient(bridge.port(), UUID.randomUUID().toString())::status);
            var key = new byte[]{-1, 0, 17};
            sdk.ddbPut(key, new byte[509]);
            check(sdk.ddbLocal(key).values().get(0).value().length == 509, "Value length");
            check(sdk.ddbStats(key).stats().get(0).entries() == 1, "Stats");
            expect("INVALID_ARGUMENT", () -> sdk.ddbPut(key, new byte[510]));
            expect("INVALID_ARGUMENT", () -> sdk.ddbPut(key, List.of(new byte[509], key), false));
            expect("INVALID_ARGUMENT", () -> sdk.ddbPut(key, List.of(key, key), true));
            check(DhtStore.parts(List.of(new byte[508], key)) == 2, "Continuation count");
            sdk.ddbDelete(key);
            check(other.ddbGet(key).values().isEmpty(), "Delete");

            String hash = "ab".repeat(20);
            sdk.ratingPut(hash, 5, "unused", "");
            byte[] stored = sdk.ddbGet(Wire.ratingKey(hash)).values().get(0).value();
            check(Arrays.equals(stored, "d1:c0:1:n0:1:si5ee".getBytes(UTF_8)), "azrating bytes");
            expect("INVALID_ARGUMENT", () -> sdk.ratingPut(hash, 0, "", ""));
            expect("INVALID_ARGUMENT", () -> sdk.tagsPut(hash, List.of("长".repeat(7)), "cd".repeat(20), "t", List.of()));
            sdk.tagsPut(hash, List.of("BOOK", "中文"), "cd".repeat(20), "t", List.of("also"));
            var decoded = Wire.decode(sdk.ddbGet(Wire.tagsKey(hash)).values().get(0).value());
            check(Arrays.equals((byte[]) decoded.get("m"), "\004book\006中文".getBytes(UTF_8)), "RCM source tags");
            check(Arrays.equals((byte[]) decoded.get("g"), "\004also".getBytes(UTF_8)), "RCM related tags");

            var room = sdk.commentsJoin(hash, "原名").room();
            check(room.equals("Download: 原名 {" + "AB".repeat(20) + "}"), "Comment room key");
            var pending = CompletableFuture.supplyAsync(() -> other.chatHistory(room, 0, 10, 2000));
            sdk.commentsSend(hash, "原名", "test", "hello");
            var page = pending.get(3, TimeUnit.SECONDS);
            check(page.messages().size() == 1 && page.messages().get(0).text().equals("hello"), "Comment delivery");
            check(other.chatHistory(room, page.cursor(), 1, 0).messages().isEmpty(), "Message cursor");
            expect("INVALID_ARGUMENT", () -> sdk.chatSend(room, "nick", "界".repeat(200)));
            sdk.commentsLeave(hash, "原名");
            expect("NOT_FOUND", () -> other.chatInfo(room));
        }
        System.out.println("Java SDK: isolated contract and wire checks passed");
    }
}
