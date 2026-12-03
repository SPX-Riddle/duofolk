package com.duofolk.common.redis;

import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestRedis;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedisPrimitivesIT {
    @Test
    void outageUsesBoundedLocalCountersAndRecoveryReturnsToSharedCounts() throws Exception {
        DockerRequirement.check();
        // The outage calls each wait out a connection timeout, so real wall time can roll the fixed window over
        // between them and a fresh window admits them again; the assertions are about the counters, so pin the time.
        Instant pinned = Instant.ofEpochSecond(119);
        try (var redis = IntegrationContainers.valkey()) {
            redis.start();
            try (var connection = TestRedis.connect("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379))) {
                var store = new RedisRateLimitStore(connection.template());
                var limiter = new FixedWindowRateLimiter(store, new InMemoryRateLimitStore(), 60, 2);
                var docker = DockerClientFactory.instance().client();
                docker.pauseContainerCmd(redis.getContainerId()).exec();
                try {
                    assertTrue(limiter.check("outage:{1}", pinned).allowed());
                    assertTrue(limiter.check("outage:{1}", pinned).allowed());
                    assertFalse(limiter.check("outage:{1}", pinned).allowed());
                } finally {
                    docker.unpauseContainerCmd(redis.getContainerId()).exec();
                }
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                boolean restored = false;
                while (!restored && System.nanoTime() < deadline) {
                    try {
                        restored = store.increment("probe:{1}", Instant.now(), 60) > 0;
                    } catch (RuntimeException reconnecting) {
                        Thread.sleep(50);
                    }
                }
                assertTrue(restored, "shared Redis access must recover");
                assertTrue(limiter.check("recovered:{1}", pinned).allowed());
                assertTrue(limiter.check("recovered:{1}", pinned).allowed());
                assertFalse(limiter.check("recovered:{1}", pinned).allowed());
            }
        }
    }

    @Test
    void sharedWindowsAndLockOwnershipUseRealRedis() {
        DockerRequirement.check();
        try (var redis = IntegrationContainers.valkey()) {
            redis.start();
            String uri = "redis://" + redis.getHost() + ":" + redis.getMappedPort(6379);
            try (var one = TestRedis.connect(uri);
                    var two = TestRedis.connect(uri)) {
                var first = new RedisRateLimitStore(one.template());
                var second = new RedisRateLimitStore(two.template());
                var locks = new RedisLockStore(one.template());
                var otherLocks = new RedisLockStore(two.template());
                Instant end = Instant.ofEpochSecond(119);
                var a = new FixedWindowRateLimiter(first, new InMemoryRateLimitStore(), 60, 2);
                var b = new FixedWindowRateLimiter(second, new InMemoryRateLimitStore(), 60, 2);
                assertTrue(a.check("rate:{42}", end).allowed());
                assertTrue(b.check("rate:{42}", end).allowed());
                assertEquals(1, a.check("rate:{42}", end).retryAfterSeconds());
                assertTrue(b.check("rate:{42}", end.plusSeconds(1)).allowed());
                assertTrue(locks.tryAcquire("lock:{42}", "owner-a", Duration.ofSeconds(30)));
                assertFalse(otherLocks.tryAcquire("lock:{42}", "owner-b", Duration.ofSeconds(30)));
                assertFalse(otherLocks.releaseIfOwned("lock:{42}", "owner-b"));
                assertFalse(otherLocks.renewIfOwned("lock:{42}", "owner-b", Duration.ofSeconds(30)));
                assertTrue(locks.renewIfOwned("lock:{42}", "owner-a", Duration.ofSeconds(30)));
                assertTrue(locks.releaseIfOwned("lock:{42}", "owner-a"));
                assertTrue(otherLocks.tryAcquire("lock:{42}", "owner-b", Duration.ofSeconds(30)));
            }
        }
    }

    @Test
    void loginLockoutLocksAfterTheLimitAndASuccessResetsTheCount() {
        DockerRequirement.check();
        try (var redis = IntegrationContainers.valkey()) {
            redis.start();
            try (var connection = TestRedis.connect("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379))) {
                var lockout =
                        new LoginLockout(new ScriptedRedis(connection.template()), "test", 3, Duration.ofMinutes(15));
                lockout.failed("alice");
                lockout.failed("alice");
                lockout.succeeded("alice");
                lockout.failed("alice");
                lockout.failed("alice");
                assertEquals(0, lockout.lockedSeconds("alice"));
                lockout.failed("alice");
                long locked = lockout.lockedSeconds("alice");
                assertTrue(locked > 890 && locked <= 900, "locked for " + locked + " seconds");
                assertEquals(0, lockout.lockedSeconds("bob"));
            }
        }
    }
}
