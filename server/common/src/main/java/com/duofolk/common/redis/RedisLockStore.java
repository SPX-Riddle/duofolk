package com.duofolk.common.redis;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

public class RedisLockStore implements DistributedLock.LockStore {
    private static final RedisScript<Long> RELEASE = RedisScript.of(DistributedLock.RELEASE_LUA, Long.class);
    private static final RedisScript<Long> RENEW = RedisScript.of(DistributedLock.RENEW_LUA, Long.class);
    private final StringRedisTemplate redis;

    public RedisLockStore(StringRedisTemplate redis) {
        this.redis = Objects.requireNonNull(redis);
    }

    @Override
    public boolean tryAcquire(String key, String token, Duration ttl) {
        validate(token, ttl);
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, token, ttl));
    }

    @Override
    public boolean releaseIfOwned(String key, String token) {
        return Long.valueOf(1).equals(redis.execute(RELEASE, List.of(key), token));
    }

    @Override
    public boolean renewIfOwned(String key, String token, Duration ttl) {
        validate(token, ttl);
        return Long.valueOf(1).equals(redis.execute(RENEW, List.of(key), token, Long.toString(ttl.toMillis())));
    }

    private static void validate(String token, Duration ttl) {
        if (token == null || token.isBlank() || ttl.toMillis() <= 0) {
            throw new IllegalArgumentException("Lock token and positive millisecond TTL are required");
        }
    }
}
