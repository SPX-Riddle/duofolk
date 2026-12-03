package com.duofolk.common.redis;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public class RedisRateLimitStore implements RateLimitStore {
    private static final RedisScript<Long> INCREMENT = RedisScript.of("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end
            return count
            """, Long.class);
    private final StringRedisTemplate redis;

    public RedisRateLimitStore(StringRedisTemplate redis) {
        this.redis = Objects.requireNonNull(redis);
    }

    @Override
    public long increment(String key, Instant now, long windowSeconds) {
        long window = Math.floorDiv(now.getEpochSecond(), windowSeconds);
        long remaining = windowSeconds - Math.floorMod(now.getEpochSecond(), windowSeconds);
        Long count = redis.execute(INCREMENT, List.of(key + ":" + window), Long.toString(remaining));
        if (count == null) {
            throw new IllegalStateException("Redis did not return a rate-limit count");
        }
        return count;
    }
}
