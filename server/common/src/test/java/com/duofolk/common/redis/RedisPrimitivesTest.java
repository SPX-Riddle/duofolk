package com.duofolk.common.redis;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedisPrimitivesTest {
    @Test
    void limiterFallsBackLocallyWhenRedisFails() {
        FakeCounter shared = new FakeCounter(true);
        FakeCounter local = new FakeCounter(false);
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(shared, local, 60, 2);
        assertTrue(limiter.check("u", Instant.ofEpochSecond(10)).allowed());
        assertTrue(limiter.check("u", Instant.ofEpochSecond(11)).allowed());
        assertFalse(limiter.check("u", Instant.ofEpochSecond(12)).allowed());
    }

    @Test
    void lockTokenMustMatchForRelease() {
        FakeLock store = new FakeLock();
        DistributedLock lock = new DistributedLock(store);
        assertTrue(lock.tryAcquire("k", "a", Duration.ofSeconds(30)).isPresent());
        assertFalse(lock.release("k", "b"));
        assertTrue(lock.release("k", "a"));
    }

    @Test
    void inMemoryFallbackExpiresWindows() {
        var store = new InMemoryRateLimitStore();
        assertEquals(1, store.increment("u", Instant.ofEpochSecond(59), 60));
        assertEquals(1, store.increment("u", Instant.ofEpochSecond(60), 60));
    }

    @Test
    void inMemoryLockOnlyRenewsForOwner() {
        var store = new InMemoryLockStore();
        assertTrue(store.tryAcquire("k", "a", Duration.ofSeconds(30)));
        assertFalse(store.renewIfOwned("k", "b", Duration.ofSeconds(30)));
        assertTrue(store.renewIfOwned("k", "a", Duration.ofSeconds(30)));
    }

    static final class FakeCounter implements RateLimitStore {
        boolean fail;
        long count;

        FakeCounter(boolean fail) {
            this.fail = fail;
        }

        public long increment(String k, Instant n, long w) {
            if (fail) {
                throw new RuntimeException();
            }
            return ++count;
        }
    }

    static final class FakeLock implements DistributedLock.LockStore {
        String value;

        public boolean tryAcquire(String k, String t, Duration ttl) {
            if (value != null) {
                return false;
            }
            value = t;
            return true;
        }

        public boolean releaseIfOwned(String k, String t) {
            if (!Objects.equals(value, t)) {
                return false;
            }
            value = null;
            return true;
        }

        public boolean renewIfOwned(String k, String t, Duration ttl) {
            return Objects.equals(value, t);
        }
    }
}
