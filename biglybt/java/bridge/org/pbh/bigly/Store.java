package org.pbh.bigly;

import org.pbh.bigly.BiglyClient.*;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

interface Store {
    Values read(byte[] key, int ms, boolean exhaustive, boolean highPriority) throws Exception;
    Values local(byte[] key) throws Exception;
    Stats stats(byte[] key, int ms) throws Exception;
    void put(byte[] key, List<byte[]> values, boolean anonymous, int ms) throws Exception;
    void delete(byte[] key, int ms) throws Exception;

    /** Explicit in-process test backend. No discovery, peers, or network fallbacks. */
    final class Memory implements Store {
        private final Map<String, List<Value>> data = new ConcurrentHashMap<>();
        private final AtomicLong version = new AtomicLong();

        private static String id(byte[] key) { return Base64.getEncoder().encodeToString(key); }

        @Override public Values local(byte[] key) {
            return new Values(data.getOrDefault(id(key), List.of()), false, false);
        }

        @Override public Values read(byte[] key, int ms, boolean exhaustive, boolean highPriority) {
            return local(key);
        }

        @Override public Stats stats(byte[] key, int ms) {
            var values = local(key).values();
            int size = values.stream().mapToInt(v -> v.value().length).sum();
            return new Stats(List.of(new Stat(values.size(), size, 0, 1)), false, false);
        }

        @Override public void put(byte[] key, List<byte[]> values, boolean anonymous, int ms) {
            long now = System.currentTimeMillis();
            long rev = version.incrementAndGet();
            data.put(id(key), values.stream().map(bytes -> new Value(bytes, now, rev)).toList());
        }

        @Override public void delete(byte[] key, int ms) { data.remove(id(key)); }
    }
}
