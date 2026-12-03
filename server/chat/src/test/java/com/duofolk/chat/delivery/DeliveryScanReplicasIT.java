package com.duofolk.chat.delivery;

import com.duofolk.chat.messaging.ChatTestSupport;
import com.duofolk.chat.messaging.ConversationNotifications;
import com.duofolk.common.redis.TaskLeases;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The delivery scan on two replicas (09 section 5.7): one replica runs it at a time, so an Agent with queued turns
 * is woken once, and the other replica takes the scan over when the first one stops.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DeliveryScanReplicasIT {
    static final Duration LEASE = Duration.ofMillis(500);
    TurnFixture fixture;

    @BeforeAll
    void start() {
        fixture = new TurnFixture();
    }

    @BeforeEach
    void reset() {
        fixture.reset();
    }

    @AfterAll
    void stop() {
        if (fixture != null) {
            fixture.close();
        }
    }

    /** One replica: its own worker, its own view of the Agent's connections, its own lease. */
    final class Replica {
        final AtomicInteger wakeups = new AtomicInteger();
        final TaskLeases leases = new TaskLeases(fixture.redis, LEASE);
        final DeliveryMaintenance maintenance;

        Replica() {
            var push = new ChatTestSupport.Push() {
                @Override
                public void deliveryAvailable(long agent) {
                    wakeups.incrementAndGet();
                }
            };
            push.online.add(TurnFixture.AGENT);
            var worker = new DeliveryWorker(
                    fixture.db.json,
                    fixture.mappers.delivery(),
                    fixture.turns,
                    fixture.mappers.prompts(fixture.db, fixture.attachments, ZoneId.of("UTC")),
                    fixture.accounts,
                    push,
                    fixture.mappers.beans.getBeanProvider(ConversationNotifications.class),
                    new SimpleMeterRegistry(),
                    Clock.systemUTC(),
                    600);
            maintenance = new DeliveryMaintenance(worker, leases);
        }
    }

    @Test
    void anAgentIsWokenByOneReplicaAndTheOtherTakesOver() throws Exception {
        fixture.trigger(fixture.direct(), false);
        var a = new Replica();
        var b = new Replica();
        for (int round = 0; round < 3; round++) {
            CompletableFuture.allOf(
                            CompletableFuture.runAsync(a.maintenance::scan),
                            CompletableFuture.runAsync(b.maintenance::scan))
                    .join();
        }
        assertEquals(1, a.wakeups.get() + b.wakeups.get(), "one replica scans; it wakes the Agent once");
        var holder = a.wakeups.get() == 1 ? a : b;
        var other = holder == a ? b : a;

        // The holder stops without handing over; once its lease lapses the other replica scans.
        other.maintenance.scan();
        assertEquals(0, other.wakeups.get());
        Thread.sleep(LEASE.toMillis() + 200);
        other.maintenance.scan();
        assertEquals(1, other.wakeups.get());
        assertEquals(1, holder.wakeups.get());
    }

    @Test
    void idleScan() throws Exception {
        var a = new Replica();
        var b = new Replica();
        a.maintenance.scan();
        fixture.report("idle delivery scan, lease holder", 1, fixture.counter.during(a.maintenance::scan));
        fixture.report("idle delivery scan, other replica", 1, fixture.counter.during(b.maintenance::scan));
        assertEquals(0, a.wakeups.get() + b.wakeups.get());
    }
}
