package org.pbh.bigly;

import com.biglybt.pif.ipc.IPCException;
import com.vuze.plugins.azmsgsync.MsgSyncHandler;
import com.vuze.plugins.azmsgsync.MsgSyncPlugin;
import org.pbh.bigly.BiglyClient.*;

import java.io.IOException;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Shared subscriptions; history is a local cursor over received callbacks, not an archive. */
final class Rooms implements AutoCloseable {
    private final MsgSyncPlugin sync;
    private final Map<String, Subscription> joined = new ConcurrentHashMap<>();

    Rooms(MsgSyncPlugin sync) { this.sync = sync; }

    int size() { return joined.size(); }

    Room peek(String room, int timeoutMs) throws IPCException {
        if (sync == null) {
            var existing = joined.get(room);
            return existing == null ? new Room(room, false, 0, 0, 0) : existing.info();
        }
        var reply = sync.peekMessageHandler(Map.of("key", room.getBytes(UTF_8), "timeout", timeoutMs));
        return new Room(room, reply.containsKey("m"), count(reply, "n"), 0, count(reply, "m"));
    }

    synchronized Room join(String room, int timeoutMs) throws IPCException {
        var channel = joined.get(room);
        if (channel == null) {
            channel = new Subscription(room, sync);
            channel.start(timeoutMs);
            joined.put(room, channel);
        }
        return channel.info();
    }

    Subscription get(String room) {
        var subscription = joined.get(room);
        if (subscription == null) throw missing();
        return subscription;
    }

    synchronized void leave(String room) throws IPCException {
        var subscription = joined.remove(room);
        if (subscription != null) subscription.stop();
    }

    @Override public synchronized void close() {
        for (var room : joined.keySet()) {
            try {
                leave(room);
            } catch (IPCException ignored) {
                // The upstream core may already be shutting down.
            }
        }
    }

    private static Problem missing() { return new Problem(404, "NOT_FOUND", "Join this room first"); }

    private static int count(Map<String, Object> map, String field) {
        return map.get(field) instanceof Number n ? Math.max(0, n.intValue()) : 0;
    }

    // azmsgsync invokes both public callback methods by reflection.
    public static final class Subscription {
        private final String name;
        private final MsgSyncPlugin sync;
        private final Map<String, Message> events = new LinkedHashMap<>();
        private Object handler;
        private boolean readOnly;
        private boolean stopped;
        private byte[] myKey;
        private byte[] previous;
        private long wireSequence;
        private long cursor;

        Subscription(String name, MsgSyncPlugin sync) {
            this.name = name;
            this.sync = sync;
        }

        synchronized void start(int timeoutMs) throws IPCException {
            if (sync == null) return;
            var reply = sync.getMessageHandler(Map.of(
                "key", name.getBytes(UTF_8), "listener", this, "timeout", timeoutMs));
            handler = reply.get("handler");
            myKey = (byte[]) reply.get("pk");
            readOnly = Boolean.TRUE.equals(reply.get("ro"));
        }

        synchronized Room info() throws IPCException {
            if (stopped) throw missing();
            if (sync == null) return new Room(name, true, 1, 1, events.size());
            var status = sync.getStatus(Map.of("handler", handler));
            return new Room(name, count(status, "status") == MsgSyncHandler.ST_RUNNING,
                count(status, "node_est"), count(status, "nodes_live"), count(status, "msg_count"));
        }

        synchronized void send(String nick, String text) throws IOException, IPCException {
            if (stopped) throw missing();
            if (readOnly) throw Problem.readOnly();
            byte[] payload = Wire.message(nick, text, previous, wireSequence + 1);
            if (sync != null) {
                sync.sendMessage(Map.of("handler", handler, "content", payload));
            } else {
                accept(UUID.randomUUID().toString().getBytes(UTF_8), payload, 0, true);
            }
        }

        public synchronized void messageReceived(Map<String, Object> message) {
            if (stopped || message.containsKey("error")) return;
            if (message.get("content") instanceof byte[] content && message.get("id") instanceof byte[] id
                    && message.get("pk") instanceof byte[] sender) {
                accept(id, content, count(message, "age"), Arrays.equals(myKey, sender));
            }
        }

        public Map<String, Object> chatRequested(Map<String, Object> request) throws IPCException {
            throw new IPCException("Private invitations are not accepted");
        }

        private void accept(byte[] id, byte[] content, int ageSeconds, boolean mine) {
            var key = Base64.getEncoder().encodeToString(id);
            if (events.containsKey(key)) return;
            var data = Wire.decode(content);
            if (!(data.get("msg") instanceof byte[] msg) || msg.length == 0) return;
            String nick = data.get("nick") instanceof byte[] n ? new String(n, UTF_8) : "";
            long time = System.currentTimeMillis() - ageSeconds * 1000L;
            events.put(key, new Message(++cursor, key, nick, new String(msg, UTF_8), time, mine));
            if (events.size() > 512) events.remove(events.keySet().iterator().next());
            previous = id;
            wireSequence = data.get("seq") instanceof Number seq ? seq.longValue() : wireSequence + 1;
            notifyAll();
        }

        synchronized History history(long after, int limit, int waitMs) throws InterruptedException {
            long remaining = TimeUnit.MILLISECONDS.toNanos(waitMs);
            long deadline = System.nanoTime() + remaining;
            while (!stopped && cursor <= after && remaining > 0) {
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
                remaining = deadline - System.nanoTime();
            }
            if (stopped) throw missing();
            var messages = events.values().stream().filter(m -> m.sequence() > after).limit(limit).toList();
            return new History(messages, messages.isEmpty() ? after : messages.get(messages.size() - 1).sequence());
        }

        synchronized void stop() throws IPCException {
            stopped = true;
            notifyAll();
            if (sync != null) sync.removeMessageHandler(Map.of("handler", handler));
        }
    }
}
