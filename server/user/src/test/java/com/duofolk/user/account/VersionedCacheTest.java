package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.redis.ScriptedRedis;
import io.lettuce.core.RedisCommandTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** However the Redis client reports a failure, a fence fails with the service's retryable error. */
class VersionedCacheTest {
    private static final Duration TTL = Duration.ofMinutes(1);
    private final ApiException unavailable = new ApiException(ErrorCode.AUTH_SERVICE_UNAVAILABLE, "unavailable");

    private VersionedCache failingWith(RuntimeException failure) {
        var template = new StringRedisTemplate() {
            @Override
            public <T> T execute(RedisCallback<T> action) {
                throw failure;
            }
        };
        return new VersionedCache(new ScriptedRedis(template, () -> unavailable));
    }

    @Test
    void oneEntryAndABatchFailTheSameWay() {
        for (var failure : List.<RuntimeException>of(
                new QueryTimeoutException("no answer"),
                new RedisCommandTimeoutException("no answer"),
                new CompletionException(new RedisCommandTimeoutException("reset")))) {
            var cache = failingWith(failure);
            var batch = List.of(VersionedCache.Entry.of("a", 1, 1, null), VersionedCache.Entry.of("b", 1, 1, null));
            assertSame(unavailable, assertThrows(ApiException.class, () -> cache.fence("a", 1, 2, TTL)), "" + failure);
            assertSame(unavailable, assertThrows(ApiException.class, () -> cache.fence("a", "f", 1, 2, TTL)));
            assertSame(unavailable, assertThrows(ApiException.class, () -> cache.fenceAll(batch, TTL)), "" + failure);
            // Fills and reads only cost a database read.
            cache.fill("a", 1, 1, Map.of(), TTL);
            cache.fillAll(batch, TTL);
            assertNull(cache.get("a"));
            assertEquals(Map.of(), cache.getAll(List.of("a", "b")));
        }
    }
}
