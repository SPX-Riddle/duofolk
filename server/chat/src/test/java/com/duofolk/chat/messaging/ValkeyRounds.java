package com.duofolk.chat.messaging;

import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.TestRedis;
import io.lettuce.core.event.command.CommandFailedEvent;
import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.event.command.CommandStartedEvent;
import io.lettuce.core.event.command.CommandSucceededEvent;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Counts serial Valkey round trips: a command that starts while another is still waiting for its answer travels
 * with it, so only a command sent while none is outstanding begins a new round trip. MySQL round trips come from
 * {@link MysqlRounds} where the fixture installs it, otherwise each statement counts as one.
 */
final class ValkeyRounds implements CommandListener {
    private final AtomicInteger outstanding = new AtomicInteger();
    private final AtomicLong rounds = new AtomicLong();

    /**
     * What one step sent: the counted accesses, the serial Valkey round trips among them and the MySQL requests
     * (several statements sent together are one).
     */
    record Cost(AccessCounter.Counts counts, long valkeyRounds, long mysqlRounds) {
        long roundTrips() {
            return mysqlRounds + valkeyRounds + counts.http();
        }

        void report(String operation, int count) {
            System.out.printf(
                    "ACCESS %s %d: MySQL %d (%d round trips), Valkey %d (%d round trips), HTTP %d, round trips %d%n",
                    operation,
                    count,
                    counts.mysql(),
                    mysqlRounds,
                    counts.valkey(),
                    valkeyRounds,
                    counts.http(),
                    roundTrips());
        }
    }

    static ValkeyRounds on(TestRedis redis) {
        var listener = new ValkeyRounds();
        redis.factory().getRequiredNativeClient().addListener(listener);
        return listener;
    }

    long count() {
        return rounds.get();
    }

    Cost measure(AccessCounter counter, AccessCounter.Action action) throws Exception {
        long before = count();
        long sent = MysqlRounds.count();
        var counts = counter.during(action);
        long requests = MysqlRounds.count() - sent;
        return new Cost(counts, count() - before, requests == 0 ? counts.mysql() : requests);
    }

    @Override
    public void commandStarted(CommandStartedEvent event) {
        if (outstanding.getAndIncrement() == 0) {
            rounds.incrementAndGet();
        }
    }

    @Override
    public void commandSucceeded(CommandSucceededEvent event) {
        outstanding.decrementAndGet();
    }

    @Override
    public void commandFailed(CommandFailedEvent event) {
        outstanding.decrementAndGet();
    }
}
