package org.pbh.bigly;

import com.biglybt.core.dht.router.DHTRouterStats;
import org.pbh.bigly.BiglyClient.Status;

import java.util.List;
import java.util.Map;

import static org.pbh.bigly.Problem.require;

record Service(String mode, boolean writable, Store store, Rooms rooms, Live live) implements AutoCloseable {
    private static final Map<String, Boolean> OK = Map.of("ok", true);

    private Status status() {
        long contacts = 0, nodes = 0;
        boolean ready = true;
        if (live != null) {
            ready = live.db().isInitialized() && live.db().isAvailable();
            for (var dht : live.dht().getDHTs()) {
                if (dht == null) continue;
                contacts += dht.getRouter().getStats().getStats()[DHTRouterStats.ST_CONTACTS_LIVE];
                nodes = Math.max(nodes, dht.getControl().getStats().getEstimatedDHTSize());
            }
        }
        return new Status(mode, ready, writable, nodes, contacts, rooms == null ? 0 : rooms.size());
    }

    Object execute(String method, Request req) throws Exception {
        int ms = req.timeoutMs();
        if (method.equals("status")) return status();
        if (live != null && (!live.db().isInitialized() || !live.db().isAvailable())) throw Problem.notReady();
        if (!writable && (method.endsWith(".put") || method.endsWith(".delete") ||
                method.endsWith(".send") || method.endsWith(".join"))) throw Problem.readOnly();
        switch (method) {
            case "ddb.get" -> { return store.read(req.key(), ms, req.flag("exhaustive"), req.flag("highPriority")); }
            case "ddb.local" -> { return store.local(req.key()); }
            case "ddb.stats" -> { return store.stats(req.key(), ms); }
            case "ddb.put" -> store.put(req.key(), req.values(), req.flag("anonymous"), ms);
            case "ddb.delete" -> store.delete(req.key(), ms);
            case "rating.put" -> {
                var bytes = Wire.rating((int) req.number("score", 0, 1, 5), req.text("nick"), req.text("comment"));
                store.put(Wire.ratingKey(req.hash()), List.of(bytes), true, ms);
            }
            case "rating.get" -> { return Wire.ratings(store.read(Wire.ratingKey(req.hash()), ms, true, false)); }
            case "rating.delete" -> store.delete(Wire.ratingKey(req.hash()), ms);
            case "tags.put" -> {
                String hash = req.hash(), target = req.hash("relatedHash");
                require(!hash.equals(target), "The related torrent must be different");
                var otherTags = req.body().has("relatedTags") ? req.strings("relatedTags") : List.<String>of();
                var bytes = Wire.association(req.strings("tags"), target, req.nonBlank("relatedTitle"), otherTags);
                store.put(Wire.tagsKey(hash), List.of(bytes), true, ms);
            }
            case "tags.get" -> { return Wire.tags(store.read(Wire.tagsKey(req.hash()), ms, false, false)); }
            case "tags.delete" -> store.delete(Wire.tagsKey(req.hash()), ms);
            case "chat.peek", "chat.join", "chat.info", "chat.send", "chat.history", "chat.leave",
                 "comments.peek", "comments.join", "comments.send", "comments.history", "comments.leave" -> {
                if (rooms == null) throw Problem.notReady();
                String name = method.startsWith("comments.")
                    ? BiglyClient.commentRoom(req.hash(), req.nonBlank("name")) : req.nonBlank("room");
                switch (method.substring(method.indexOf('.') + 1)) {
                    case "peek" -> { return rooms.peek(name, ms); }
                    case "join" -> { return rooms.join(name, ms); }
                    case "info" -> { return rooms.get(name).info(); }
                    case "leave" -> rooms.leave(name);
                    case "send" -> rooms.get(name).send(req.text("nick"), req.nonBlank("text"));
                    case "history" -> {
                        return rooms.get(name).history(req.number("after", 0, 0, Long.MAX_VALUE),
                            (int) req.number("limit", 100, 1, 512), (int) req.number("waitMs", 0, 0, ms));
                    }
                    default -> throw new AssertionError(method);
                }
            }
            default -> throw new Problem(404, "NOT_FOUND", "Unknown method");
        }
        return OK;
    }

    @Override public void close() {
        if (rooms != null) rooms.close();
        if (live != null) live.close();
    }
}
