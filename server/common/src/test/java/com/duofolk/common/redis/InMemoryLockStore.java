package com.duofolk.common.redis;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class InMemoryLockStore implements DistributedLock.LockStore {
    private final Map<String, Entry> locks = new ConcurrentHashMap<>();

    @Override
    public boolean tryAcquire(String key, String token, Duration ttl) {
        Instant expires = Instant.now().plus(ttl);
        Entry result = locks.compute(key, (ignored, current) -> {
            if (current == null || current.expiresAt().isBefore(Instant.now())) {
                return new Entry(token, expires);
            }
            return current;
        });
        return result.token().equals(token);
    }

    @Override
    public boolean releaseIfOwned(String key, String token) {
        return locks.remove(
                key,
                new Entry(
                        token,
                        locks.getOrDefault(key, new Entry("", Instant.EPOCH)).expiresAt()));
    }

    @Override
    public boolean renewIfOwned(String key, String token, Duration ttl) {
        Entry result = locks.computeIfPresent(
                key,
                (ignored, current) -> current.token().equals(token)
                        ? new Entry(token, Instant.now().plus(ttl))
                        : current);
        return result != null && result.token().equals(token);
    }

    private record Entry(String token, Instant expiresAt) {}
}
