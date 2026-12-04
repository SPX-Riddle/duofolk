package com.duofolk.chat.delivery;

import com.duofolk.common.test.RedisRounds;
import com.duofolk.common.test.TestRedis;

/** Counts serial Valkey dependencies, independent of response timing. */
final class TurnRounds {
    private final RedisRounds rounds;

    private TurnRounds(RedisRounds rounds) {
        this.rounds = rounds;
    }

    static TurnRounds on(TestRedis redis) {
        return new TurnRounds(redis.rounds());
    }

    long count() {
        return rounds.count();
    }
}
