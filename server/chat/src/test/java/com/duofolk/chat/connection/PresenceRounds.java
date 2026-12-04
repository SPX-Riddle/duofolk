package com.duofolk.chat.connection;

import com.duofolk.common.test.RedisRounds;
import com.duofolk.common.test.TestRedis;

/** Counts serial Valkey dependencies, independent of response timing. */
final class PresenceRounds {
    private final RedisRounds rounds;

    private PresenceRounds(RedisRounds rounds) {
        this.rounds = rounds;
    }

    static PresenceRounds on(TestRedis redis) {
        return new PresenceRounds(redis.rounds());
    }

    long count() {
        return rounds.count();
    }
}
