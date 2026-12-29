package org.pbh.bigly;

import com.biglybt.pif.ddb.DistributedDatabase;
import com.biglybt.pif.ddb.DistributedDatabaseEvent;
import com.biglybt.pif.ddb.DistributedDatabaseException;
import com.biglybt.pif.ddb.DistributedDatabaseKey;
import com.biglybt.pif.ddb.DistributedDatabaseListener;
import com.biglybt.pif.ddb.DistributedDatabaseValue;
import org.pbh.bigly.BiglyClient.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.biglybt.pif.ddb.DistributedDatabaseEvent.*;

/** Maps BiglyBT's asynchronous callbacks to a bounded wait with explicit partial results. */
record DhtStore(DistributedDatabase db) implements Store {
    private static Value value(DistributedDatabaseValue v) throws DistributedDatabaseException {
        return new Value((byte[]) v.getValue(byte[].class), v.getCreationTime(), v.getVersion());
    }

    private static final class Results implements DistributedDatabaseListener {
        final CountDownLatch done;
        final List<Value> values = new ArrayList<>();
        final List<Stat> stats = new ArrayList<>();
        boolean diversified;
        boolean timedOut;
        boolean closed;
        DistributedDatabaseException error;

        Results(int parts) { done = new CountDownLatch(parts); }

        @Override public synchronized void event(DistributedDatabaseEvent event) {
            if (closed) return;
            try {
                switch (event.getType()) {
                    case ET_VALUE_READ -> values.add(value(event.getValue()));
                    case ET_KEY_STATS_READ -> {
                        var s = event.getKeyStats();
                        stats.add(new Stat(s.getEntryCount(), s.getSize(), s.getReadsPerMinute(), s.getDiversification()));
                    }
                    case ET_DIVERSIFIED -> diversified = true;
                    case ET_OPERATION_TIMEOUT, ET_OPERATION_COMPLETE -> {
                        timedOut |= event.getType() == ET_OPERATION_TIMEOUT;
                        done.countDown();
                    }
                    default -> { /* Starts and per-replica write events are not completion. */ }
                }
            } catch (DistributedDatabaseException e) {
                error = e;
                done.countDown();
            }
        }

        void await(int ms, boolean write) throws InterruptedException, DistributedDatabaseException {
            boolean complete = done.await(ms, TimeUnit.MILLISECONDS);
            synchronized (this) {
                closed = true;
                timedOut |= !complete;
                if (error != null) throw error;
                if (write && timedOut) throw Problem.timeout();
            }
        }
    }

    @Override public Values read(byte[] key, int ms, boolean exhaustive, boolean highPriority) throws Exception {
        var replies = new Results(1);
        int flags = (exhaustive ? DistributedDatabase.OP_EXHAUSTIVE_READ : 0) |
                    (highPriority ? DistributedDatabase.OP_PRIORITY_HIGH : 0);
        db.read(replies, db.createKey(key, "SDK read"), ms, flags);
        replies.await(ms, false);
        return new Values(replies.values, replies.timedOut, replies.diversified);
    }

    @Override public Values local(byte[] key) throws DistributedDatabaseException {
        var result = new ArrayList<Value>();
        for (var v : db.getValues(db.createKey(key, "SDK local"))) result.add(value(v));
        return new Values(result, false, false);
    }

    @Override public Stats stats(byte[] key, int ms) throws Exception {
        var replies = new Results(1);
        db.readKeyStats(replies, db.createKey(key, "SDK stats"), ms);
        replies.await(ms, false);
        return new Stats(replies.stats, replies.timedOut, replies.diversified);
    }

    @Override public void put(byte[] key, List<byte[]> values, boolean anonymous, int ms) throws Exception {
        var k = db.createKey(key, "SDK write");
        if (anonymous) k.setFlags(DistributedDatabaseKey.FL_ANON);
        var items = new DistributedDatabaseValue[values.size()];
        for (int i = 0; i < items.length; i++) items[i] = db.createValue(values.get(i));
        var completion = new Results(parts(values));
        db.write(completion, k, items);
        completion.await(ms, true);
    }

    // DDBaseImpl.write emits one completion per packed continuation, in arbitrary order.
    static int parts(List<byte[]> values) {
        if (values.size() == 1) return 1;
        int count = 1, used = 1;
        for (var bytes : values) {
            if (used + bytes.length >= 510) {
                count++;
                used = 1;
            }
            used += 2 + bytes.length;
        }
        return count;
    }

    @Override public void delete(byte[] key, int ms) throws Exception {
        var completion = new Results(1);
        db.delete(completion, db.createKey(key, "SDK delete"));
        completion.await(ms, true);
    }
}
