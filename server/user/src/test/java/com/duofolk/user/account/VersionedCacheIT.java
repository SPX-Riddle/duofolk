package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestRedis;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisCallback;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionedCacheIT {
    @Test
    void aChangeFencesFillsReadBeforeItAndVersionsNeverGoBack() {
        try (var redis = IntegrationContainers.valkey()) {
            redis.start();
            try (var connection = TestRedis.connect("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379))) {
                var cache = new VersionedCache(new ScriptedRedis(connection.template()));
                var ttl = Duration.ofMinutes(1);
                cache.fill("k", 1, 1, Map.of("name", "old"), ttl);
                assertEquals("old", cache.get("k").get("name"));
                // A change raised the profile version and fenced the entry inside its transaction.
                cache.fence("k", 1, 2, ttl);
                assertNull(cache.get("k"));
                // A fill that read the database before the change commits late and is rejected.
                cache.fill("k", 1, 1, Map.of("name", "old"), ttl);
                assertNull(cache.get("k"));
                cache.fill("k", 1, 2, Map.of("name", "new"), ttl);
                assertEquals("new", cache.get("k").get("name"));
                // A repeated fence at the same versions keeps the data; an older fence is ignored.
                cache.fence("k", 1, 2, ttl);
                cache.fence("k", 0, 9, ttl);
                assertEquals("new", cache.get("k").get("name"));
                // Either version moving forward fences again.
                cache.fence("k", 2, 2, ttl);
                assertNull(cache.get("k"));
            }
        }
    }

    @Test
    void batchesRunOnTheSharedConnectionWithoutOpeningNewOnes() {
        try (var redis = IntegrationContainers.valkey()) {
            redis.start();
            try (var connection = TestRedis.connect("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379))) {
                var cache = new VersionedCache(new ScriptedRedis(connection.template()));
                var ttl = Duration.ofMinutes(1);
                var keys = IntStream.range(0, 50)
                        .mapToObj(i -> "user:profile:{" + i + "}")
                        .toList();
                var entries = keys.stream()
                        .map(key -> VersionedCache.Entry.of(key, 1, 1, Map.of("name", key)))
                        .toList();
                cache.getAll(keys);
                long before = connectionsReceived(connection);

                cache.fillAll(entries, ttl);
                for (int round = 0; round < 5; round++) {
                    var read = cache.getAll(keys);
                    assertEquals(keys, List.copyOf(read.keySet()));
                    assertEquals(
                            "user:profile:{7}", read.get("user:profile:{7}").get("name"));
                }
                cache.fenceAll(
                        entries.subList(0, 10).stream()
                                .map(entry -> VersionedCache.Entry.of(entry.key(), 1, 2, null))
                                .toList(),
                        ttl);
                var afterFence = cache.getAll(keys);

                assertEquals(40, afterFence.size());
                assertTrue(afterFence.keySet().stream().noneMatch(keys.subList(0, 10)::contains));
                assertEquals(before, connectionsReceived(connection));
            }
        }
    }

    @Test
    void anUnansweredBatchReadsTheDatabaseSkipsTheFillAndFailsTheFence() {
        try (var redis = IntegrationContainers.valkey()) {
            redis.start();
            try (var connection = TestRedis.connect("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379))) {
                var cache = new VersionedCache(new ScriptedRedis(connection.template()));
                var ttl = Duration.ofMinutes(1);
                var entries = List.of(
                        VersionedCache.Entry.of("a", 1, 1, Map.of()), VersionedCache.Entry.of("b", 1, 1, Map.of()));
                cache.fillAll(entries, ttl);
                redis.getDockerClient()
                        .pauseContainerCmd(redis.getContainerId())
                        .exec();

                assertEquals(Map.of(), cache.getAll(List.of("a", "b")));
                cache.fillAll(entries, ttl);
                assertThrows(ApiException.class, () -> cache.fenceAll(entries, ttl));
                redis.getDockerClient()
                        .unpauseContainerCmd(redis.getContainerId())
                        .exec();
            }
        }
    }

    /**
     * A fence that cannot be written fails its change with the error the service reports as retryable, whether
     * it was one entry or a batch, and whether Valkey did not answer or refused the write.
     */
    @Test
    void aFailedFenceFailsWithTheSameRetryableErrorAloneOrInABatch() {
        try (var redis = IntegrationContainers.valkey()) {
            redis.start();
            try (var connection = TestRedis.connect("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379))) {
                var unavailable = new ApiException(ErrorCode.AUTH_SERVICE_UNAVAILABLE, "unavailable");
                var cache = new VersionedCache(new ScriptedRedis(connection.template(), () -> unavailable));
                var ttl = Duration.ofMinutes(1);
                var entries = List.of(
                        VersionedCache.Entry.of("a", 1, 1, null), VersionedCache.Entry.of("b", "f", 1, 1, null));

                // Valkey refuses every write once it is out of memory.
                connection.template().execute((RedisCallback<Object>) c -> {
                    c.serverCommands().setConfig("maxmemory", "1");
                    c.serverCommands().setConfig("maxmemory-policy", "noeviction");
                    return null;
                });
                assertSame(unavailable, assertThrows(ApiException.class, () -> cache.fence("a", 1, 2, ttl)));
                assertSame(unavailable, assertThrows(ApiException.class, () -> cache.fenceAll(entries, ttl)));
                connection.template().execute((RedisCallback<Object>) c -> {
                    c.serverCommands().setConfig("maxmemory", "0");
                    return null;
                });

                // Valkey does not answer.
                redis.getDockerClient()
                        .pauseContainerCmd(redis.getContainerId())
                        .exec();
                try {
                    assertSame(unavailable, assertThrows(ApiException.class, () -> cache.fence("a", 1, 2, ttl)));
                    assertSame(unavailable, assertThrows(ApiException.class, () -> cache.fenceAll(entries, ttl)));
                } finally {
                    redis.getDockerClient()
                            .unpauseContainerCmd(redis.getContainerId())
                            .exec();
                }
            }
        }
    }

    private static long connectionsReceived(TestRedis connection) {
        Properties stats = connection.template().execute((RedisCallback<Properties>)
                c -> c.serverCommands().info("stats"));
        return Long.parseLong(stats.getProperty("total_connections_received"));
    }
}
