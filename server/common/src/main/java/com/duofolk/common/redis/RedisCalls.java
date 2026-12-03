package com.duofolk.common.redis;

import io.lettuce.core.LettuceFutures;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.cluster.api.async.RedisClusterAsyncCommands;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/**
 * Sends one command per item back to back on the shared Lettuce connection and waits for all of them, so a
 * batch costs one round trip. Spring Data pipelining would open a dedicated connection for every call.
 */
public final class RedisCalls {
    private static final Duration TIMEOUT = Duration.ofSeconds(2);

    private RedisCalls() {}

    public static <T> List<Object> concurrently(
            StringRedisTemplate redis,
            List<T> items,
            BiFunction<RedisClusterAsyncCommands<byte[], byte[]>, T, RedisFuture<?>> command) {
        if (items.isEmpty()) {
            return List.of();
        }
        return redis.execute((RedisCallback<List<Object>>) connection -> {
            @SuppressWarnings("unchecked")
            var commands = (RedisClusterAsyncCommands<byte[], byte[]>) connection.getNativeConnection();
            var futures =
                    items.stream().map(item -> command.apply(commands, item)).toArray(RedisFuture[]::new);
            if (!LettuceFutures.awaitAll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS, futures)) {
                throw new QueryTimeoutException("Redis did not answer a batch");
            }
            var results = new ArrayList<Object>();
            for (var future : futures) {
                results.add(future.toCompletableFuture().join());
            }
            return results;
        });
    }

    public static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    public static String text(Object value) {
        return value == null ? null : new String((byte[]) value, StandardCharsets.UTF_8);
    }
}
