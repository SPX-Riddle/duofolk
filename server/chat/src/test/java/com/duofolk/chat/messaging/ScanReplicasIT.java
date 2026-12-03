package com.duofolk.chat.messaging;

import com.duofolk.chat.events.AccountLifecycleEffects;
import com.duofolk.chat.events.RecordingReceipts;
import com.duofolk.chat.search.MessageSearch;
import com.duofolk.chat.search.MessageSearchIndex;
import com.duofolk.common.redis.TaskLeases;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static com.duofolk.chat.messaging.ReadFixture.FIRST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The chat scans that one replica runs at a time (09 section 5.7), on two replicas of the services sharing one MySQL
 * and one Valkey: each piece of work is done once, and the other replica takes over when the first one stops.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ScanReplicasIT {
    static final Duration LEASE = Duration.ofMillis(500);
    ReadFixture fixture;
    /** How often each message was indexed, by any replica. */
    final Map<Long, AtomicInteger> indexed = new ConcurrentHashMap<>();

    @BeforeAll
    void start() {
        fixture = new ReadFixture();
    }

    @AfterAll
    void stop() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @BeforeEach
    void reset() {
        fixture.reset();
        indexed.clear();
    }

    /** One replica's scans: its own fanout and search on the shared database and Valkey, and its own leases. */
    final class Replica {
        final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        final TaskLeases leases = new TaskLeases(fixture.redis, LEASE);
        final MessageSearch search;
        final ChatMaintenance maintenance;

        Replica(Indices indices) {
            var m = fixture.mappers;
            var fanout = m.fanout(fixture.db, fixture.view, fixture.inbox, metrics);
            search = new MessageSearch(
                    fixture.db,
                    indices,
                    fixture.queries,
                    fixture.accounts,
                    m.indexTasks,
                    m.searchRebuilds,
                    m.messages,
                    m.searchSync);
            maintenance = new ChatMaintenance(fanout, search, null, null, null, null, null, leases);
        }

        double delivered() {
            return metrics.counter("chat.fanout.delivered").count();
        }
    }

    /** Indices in memory shared by the replicas, counting each message they write. */
    final class Indices extends MessageSearchIndex {
        final Set<String> created = ConcurrentHashMap.newKeySet();
        final Map<String, Watermark> marks = new ConcurrentHashMap<>();

        Indices() {
            super(null, "it-message-");
        }

        @Override
        public Map<String, State> states(List<String> names) {
            var result = new java.util.LinkedHashMap<String, State>();
            names.forEach(name -> result.put(
                    name,
                    created.contains(name)
                            ? new State(true, marks.getOrDefault(name, Watermark.EMPTY))
                            : new State(false, null)));
            return result;
        }

        @Override
        public boolean exists(String name) {
            return created.contains(name);
        }

        @Override
        public boolean ensure(String name) {
            return created.add(name);
        }

        @Override
        public void advance(Collection<String> indices, Watermark mark) {
            indices.forEach(name -> marks.put(name, mark));
        }

        @Override
        public List<Document> writeAll(List<Document> documents) {
            documents.forEach(document -> indexed.computeIfAbsent(document.messageId(), ignored -> new AtomicInteger())
                    .incrementAndGet());
            return List.of();
        }

        @Override
        public Set<String> indices() {
            return Set.copyOf(created);
        }
    }

    static void together(Runnable first, Runnable second) {
        CompletableFuture.allOf(CompletableFuture.runAsync(first), CompletableFuture.runAsync(second))
                .join();
    }

    /** Messages whose delivery never ran, as a crash leaves them; the scan takes them once they are 5 seconds old. */
    List<Long> undelivered(long conversation, int count) throws InterruptedException {
        fixture.defer = true;
        var sent = new ArrayList<Long>();
        for (int i = 0; i < count; i++) {
            sent.add(fixture.send(conversation, FIRST, "undelivered " + i));
        }
        fixture.defer = false;
        fixture.deferred.clear();
        Thread.sleep(5_200);
        return sent;
    }

    @Test
    void oneReplicaRepeatsAnUnfinishedDeliveryAndTheOtherTakesOver() throws Exception {
        var shared = new Indices();
        var a = new Replica(shared);
        var b = new Replica(shared);
        long group = fixture.group("fanout");
        undelivered(group, 3);
        together(a.maintenance::fanout, b.maintenance::fanout);
        together(a.maintenance::fanout, b.maintenance::fanout);
        assertEquals(3, a.delivered() + b.delivered(), "each message is delivered once");
        var holder = a.delivered() > 0 ? a : b;
        var other = holder == a ? b : a;
        assertEquals(0, other.delivered());

        // The holder stops without handing over; the other replica scans once the lease lapses.
        undelivered(group, 2);
        Thread.sleep(LEASE.toMillis());
        other.maintenance.fanout();
        assertEquals(2, other.delivered());
        assertEquals(3, holder.delivered());
        assertEquals(
                0, fixture.jdbc.queryForObject("SELECT COUNT(*) FROM message WHERE fanout_state = 0", Integer.class));
    }

    @Test
    void oneReplicaIndexesEachMessageAndTheOtherTakesOver() throws Exception {
        var shared = new Indices();
        var a = new Replica(shared);
        var b = new Replica(shared);
        long group = fixture.group("search");
        var first = List.of(fixture.send(group, FIRST, "one"), fixture.send(group, FIRST, "two"));
        for (int round = 0; round < 3; round++) {
            together(a.maintenance::search, b.maintenance::search);
        }
        first.forEach(message -> assertEquals(1, indexed.get(message).get(), "indexed once: " + message));

        // A replica that stops cleanly hands the synchronization over at once.
        a.leases.close();
        b.leases.close();
        var later = fixture.send(group, FIRST, "three");
        b.maintenance.search();
        a.maintenance.search();
        assertEquals(1, indexed.get(later).get());
        assertTrue(indexed.keySet().containsAll(first));
    }

    @Test
    void idleScans() throws Exception {
        var shared = new Indices();
        var a = new Replica(shared);
        var b = new Replica(shared);
        a.maintenance.fanout();
        a.maintenance.search();
        fixture.report("idle fanout scan, lease holder", 1, fixture.counter.during(a.maintenance::fanout));
        fixture.report("idle fanout scan, other replica", 1, fixture.counter.during(b.maintenance::fanout));
        fixture.report("idle search synchronization, lease holder", 1, fixture.counter.during(a.maintenance::search));
        fixture.report("idle search synchronization, other replica", 1, fixture.counter.during(b.maintenance::search));
    }

    /** Open Agent cleanups with nothing left to do but their receipt; each must be sent exactly once. */
    List<String> openCleanups(int from, int count) {
        var events = new ArrayList<String>();
        for (int i = 0; i < count; i++) {
            long user = 500 + from + i;
            String event = "cleanup-" + user;
            fixture.jdbc.update(
                    "INSERT INTO chat_lifecycle_gate(user_id, status_version, status) VALUES (?, 2, 'deactivated')",
                    user);
            fixture.jdbc.update(
                    "INSERT INTO chat_lifecycle_operation(event_id, task_id, user_id, status_version, status,"
                            + " completed, receipt_pending) VALUES (?, ?, ?, 2, 'deactivated', FALSE, TRUE)",
                    event,
                    "task-" + user,
                    user);
            events.add(event);
        }
        return events;
    }

    AccountLifecycleEffects lifecycle(RecordingReceipts receipts) {
        return fixture.mappers.lifecycle(
                fixture.db, fixture.groups, new ChatTestSupport.Turns(), fixture.push, null, receipts, 0);
    }

    static long sent(RecordingReceipts receipts, String event) {
        return receipts.sent.stream()
                .filter(receipt -> receipt.eventId().equals(event))
                .count();
    }

    @Test
    void replicasScanningTogetherFinishEachCleanupOnceAndTakeOverALapsedClaim() {
        var receiptsA = new RecordingReceipts();
        var receiptsB = new RecordingReceipts();
        var a = lifecycle(receiptsA);
        var b = lifecycle(receiptsB);
        var open = openCleanups(0, 30);
        together(a::scan, b::scan);
        together(a::scan, b::scan);
        var sent = new ArrayList<String>();
        receiptsA.sent.forEach(receipt -> sent.add(receipt.eventId()));
        receiptsB.sent.forEach(receipt -> sent.add(receipt.eventId()));
        assertEquals(open.size(), sent.size(), "one receipt for each cleanup");
        assertEquals(Set.copyOf(open), Set.copyOf(sent));

        // A replica claimed a cleanup and stopped: the others leave it alone until the claim lapses.
        var stranded = openCleanups(30, 1).getFirst();
        fixture.jdbc.update(
                "UPDATE chat_lifecycle_operation SET claimed_by = 'stopped',"
                        + " claimed_until = TIMESTAMPADD(SECOND, 60, UTC_TIMESTAMP(3)) WHERE event_id = ?",
                stranded);
        b.scan();
        assertEquals(0, sent(receiptsB, stranded));
        fixture.jdbc.update(
                "UPDATE chat_lifecycle_operation SET claimed_until = TIMESTAMPADD(SECOND, -1, UTC_TIMESTAMP(3))"
                        + " WHERE event_id = ?",
                stranded);
        b.scan();
        assertEquals(1, sent(receiptsB, stranded));
    }

    @Test
    void anOperationTakenByTheEventsReplicaIsLeftToIt() throws Exception {
        var receipts = new RecordingReceipts();
        var a = lifecycle(receipts);
        var event = openCleanups(0, 1).getFirst();
        // Claimed right after the event's commit, as the replica that applied the event does before its batches.
        assertEquals(1, fixture.mappers.lifecycleOperations.claim(event, "events-replica", 60));
        a.scan();
        a.processSafely(event);
        assertEquals(0, sent(receipts, event));

        fixture.report("idle lifecycle scan", 1, fixture.counter.during(a::scan));
    }
}
