package org.pbh.bigly;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Synchronous, thread-safe Java 17 client for a local bridge. Create once per bridge.
 * A read can return a partial result with timedOut=true. Writes are never retried.
 */
public final class BiglyClient {
    public record Status(String mode, boolean ready, boolean writable, long nodes, long contacts, int rooms) {}
    public record Value(byte[] value, long createdMs, long version) {}
    public record Values(List<Value> values, boolean timedOut, boolean diversified) {}
    public record Stat(int entries, int size, int readsPerMinute, int diversification) {}
    public record Stats(List<Stat> stats, boolean timedOut, boolean diversified) {}
    public record Room(String room, boolean available, int nodes, int participants, int messages) {}
    public record Message(long sequence, String id, String nick, String text, long timeMs, boolean mine) {}
    public record History(List<Message> messages, long cursor) {}
    public record Rating(int score, String nick, String comment) {}
    public record Ratings(List<Rating> ratings, double average, boolean timedOut) {}
    public record Related(String hash, String title, List<String> tags) {}
    public record Tags(List<String> tags, List<Related> related, boolean timedOut) {}

    public static final class Failure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String code;

        private Failure(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public String code() { return code; }
    }

    static final Gson JSON = new GsonBuilder()
        .setStrictness(Strictness.STRICT)
        .registerTypeAdapter(byte[].class, new TypeAdapter<byte[]>() {
            @Override public void write(JsonWriter out, byte[] data) throws IOException {
                out.value(Base64.getEncoder().encodeToString(data));
            }

            @Override public byte[] read(JsonReader in) throws IOException {
                return Base64.getDecoder().decode(in.nextString());
            }
        }).create();

    private final HttpClient http;
    private final URI base;
    private final String token;
    private final int timeoutMs;

    public static BiglyClient fromEnvironment() {
        return new BiglyClient(Integer.parseInt(System.getenv("BIGLYBT_PORT")), System.getenv("BIGLYBT_TOKEN"));
    }

    public BiglyClient(int port, String token) { this(port, token, 30_000); }

    public BiglyClient(int port, String token, int timeoutMs) {
        if (port < 1 || port > 65535 || timeoutMs < 1 || timeoutMs > 180_000) {
            throw new IllegalArgumentException("Invalid port or timeoutMs");
        }
        if (token == null || !token.matches("[A-Za-z0-9_-]{32,}")) {
            throw new IllegalArgumentException("Invalid BIGLYBT_TOKEN");
        }
        this.base = URI.create("http://127.0.0.1:" + port + "/v1/");
        this.token = token;
        this.timeoutMs = timeoutMs;
        this.http = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    }

    public Status status() { return call("status", Map.of(), Status.class); }

    public void ddbPut(byte[] key, byte[] value) { ddbPut(key, List.of(value), false); }

    public void ddbPut(byte[] key, List<byte[]> values, boolean anonymous) {
        write("ddb.put", Map.of("key", key, "values", values, "anonymous", anonymous));
    }

    public Values ddbGet(byte[] key) { return ddbGet(key, false, false); }

    public Values ddbGet(byte[] key, boolean exhaustive, boolean highPriority) {
        return call("ddb.get", Map.of("key", key, "exhaustive", exhaustive, "highPriority", highPriority), Values.class);
    }

    public Values ddbLocal(byte[] key) { return call("ddb.local", Map.of("key", key), Values.class); }
    public Stats ddbStats(byte[] key) { return call("ddb.stats", Map.of("key", key), Stats.class); }
    public void ddbDelete(byte[] key) { write("ddb.delete", Map.of("key", key)); }

    public Room chatPeek(String room) { return call("chat.peek", Map.of("room", room), Room.class); }
    public Room chatJoin(String room) { return call("chat.join", Map.of("room", room), Room.class); }
    public Room chatInfo(String room) { return call("chat.info", Map.of("room", room), Room.class); }

    public void chatSend(String room, String nick, String text) {
        write("chat.send", Map.of("room", room, "nick", nick, "text", text));
    }

    public History chatHistory(String room, long after, int limit, int waitMs) {
        return call("chat.history", Map.of("room", room, "after", after, "limit", limit, "waitMs", waitMs), History.class);
    }

    public void chatLeave(String room) { write("chat.leave", Map.of("room", room)); }

    public void ratingPut(String hash, int score, String nick, String comment) {
        write("rating.put", Map.of("hash", hash, "score", score, "nick", nick, "comment", comment));
    }

    public Ratings ratingGet(String hash) { return call("rating.get", Map.of("hash", hash), Ratings.class); }
    public void ratingDelete(String hash) { write("rating.delete", Map.of("hash", hash)); }

    public void tagsPut(String hash, List<String> tags, String relatedHash, String relatedTitle, List<String> relatedTags) {
        write("tags.put", Map.of("hash", hash, "tags", tags, "relatedHash", relatedHash,
            "relatedTitle", relatedTitle, "relatedTags", relatedTags));
    }

    public Tags tagsGet(String hash) { return call("tags.get", Map.of("hash", hash), Tags.class); }
    public void tagsDelete(String hash) { write("tags.delete", Map.of("hash", hash)); }

    /** Original UTF-8 torrent name, not a user's renamed download. Only use for public torrents. */
    public static String commentRoom(String hash, String name) {
        if (!hash.matches("[0-9a-fA-F]{40}") || name.isBlank()) {
            throw new IllegalArgumentException("Invalid public infohash or original torrent name");
        }
        return "Download: " + name + " {" + hash.toUpperCase(Locale.ROOT) + "}";
    }

    public Room commentsPeek(String hash, String name) {
        return call("comments.peek", Map.of("hash", hash, "name", name), Room.class);
    }

    public Room commentsJoin(String hash, String name) {
        return call("comments.join", Map.of("hash", hash, "name", name), Room.class);
    }

    public void commentsSend(String hash, String name, String nick, String text) {
        write("comments.send", Map.of("hash", hash, "name", name, "nick", nick, "text", text));
    }

    public History commentsHistory(String hash, String name, long after, int limit, int waitMs) {
        return call("comments.history", Map.of("hash", hash, "name", name, "after", after,
            "limit", limit, "waitMs", waitMs), History.class);
    }

    public void commentsLeave(String hash, String name) {
        write("comments.leave", Map.of("hash", hash, "name", name));
    }

    private void write(String method, Map<String, ?> body) {
        var result = call(method, body, JsonObject.class);
        if (!result.has("ok") || !result.get("ok").getAsBoolean()) {
            throw new Failure("PROTOCOL", "Write not acknowledged", null);
        }
    }

    private <T> T call(String method, Map<String, ?> params, Class<T> type) {
        JsonObject json = JSON.toJsonTree(params).getAsJsonObject();
        json.addProperty("timeoutMs", timeoutMs);
        var request = HttpRequest.newBuilder(base.resolve(method))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .timeout(Duration.ofMillis(timeoutMs + 5000L))
            .POST(HttpRequest.BodyPublishers.ofString(JSON.toJson(json), UTF_8))
            .build();
        try {
            var reply = http.send(request, HttpResponse.BodyHandlers.ofString(UTF_8));
            var envelope = JSON.fromJson(reply.body(), JsonObject.class);
            if (envelope == null) throw new JsonParseException("Missing response");
            if (envelope.has("error")) {
                var err = envelope.getAsJsonObject("error");
                throw new Failure(err.get("code").getAsString(), err.get("message").getAsString(), null);
            }
            if (reply.statusCode() != 200 || !envelope.has("result") || !envelope.get("result").isJsonObject()) {
                throw new JsonParseException("Invalid result for HTTP " + reply.statusCode());
            }
            return JSON.fromJson(envelope.get("result"), type);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure("INTERRUPTED", "Interrupted", e);
        } catch (IOException e) {
            throw new Failure(e instanceof HttpTimeoutException ? "TIMEOUT" : "TRANSPORT",
                "Failed to contact the local BiglyBT bridge", e);
        } catch (JsonParseException | IllegalStateException | IllegalArgumentException | NullPointerException e) {
            throw new Failure("PROTOCOL", "Invalid bridge response", e);
        }
    }
}
