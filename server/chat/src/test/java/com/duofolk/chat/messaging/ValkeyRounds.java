package com.duofolk.chat.messaging;

import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.RedisRounds;
import com.duofolk.common.test.TestRedis;

/**
 * Counts serial Valkey dependencies, independent of response timing. MySQL round trips come from
 * {@link MysqlRounds} where the fixture installs it, otherwise each statement counts as one.
 */
final class ValkeyRounds {
    private final RedisRounds rounds;

    private ValkeyRounds(RedisRounds rounds) {
        this.rounds = rounds;
    }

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
        return new ValkeyRounds(redis.rounds());
    }

    long count() {
        return rounds.count();
    }

    Cost measure(AccessCounter counter, AccessCounter.Action action) throws Exception {
        long before = count();
        long sent = MysqlRounds.count();
        var counts = counter.during(action);
        long requests = MysqlRounds.count() - sent;
        return new Cost(counts, count() - before, requests == 0 ? counts.mysql() : requests);
    }
}
