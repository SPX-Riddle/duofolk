package com.duofolk.common.redis;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

public final class DistributedLock {
    public static final String RELEASE_LUA =
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) else return 0 end";
    public static final String RENEW_LUA = "if redis.call('GET', KEYS[1]) == ARGV[1] then return "
            + "redis.call('PEXPIRE', KEYS[1], ARGV[2]) else return 0 end";
    private final LockStore store;

    public DistributedLock(LockStore store) {
        this.store = Objects.requireNonNull(store);
    }

    public Optional<String> tryAcquire(String key, String token, Duration ttl) {
        return store.tryAcquire(key, token, ttl) ? Optional.of(token) : Optional.empty();
    }

    public boolean release(String key, String token) {
        return store.releaseIfOwned(key, token);
    }

    public boolean renew(String key, String token, Duration ttl) {
        return store.renewIfOwned(key, token, ttl);
    }

    public interface LockStore {
        boolean tryAcquire(String key, String token, Duration ttl);

        boolean releaseIfOwned(String key, String token);

        boolean renewIfOwned(String key, String token, Duration ttl);
    }
}
