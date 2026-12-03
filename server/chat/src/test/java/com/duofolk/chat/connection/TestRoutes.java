package com.duofolk.chat.connection;

import com.duofolk.common.test.TestRedis;

import java.time.Duration;

/** Routes over their own Redis connection, as a separate chat replica would have. */
public final class TestRoutes {
    private TestRoutes() {}

    /** The connection lives until the test JVM exits; each call stands for one replica. */
    public static RedisConnectionRoutes connect(String url) {
        var redis = TestRedis.connect(url);
        // Liveness is not cached, so a test sees a replica key change at once.
        return new RedisConnectionRoutes(redis.template(), redis.factory(), Duration.ZERO);
    }
}
