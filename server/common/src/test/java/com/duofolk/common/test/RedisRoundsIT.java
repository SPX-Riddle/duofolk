package com.duofolk.common.test;

import com.duofolk.common.redis.RedisCalls;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.cluster.api.async.RedisClusterAsyncCommands;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisCallback;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RedisRoundsIT {
    @Test
    void batchesCostOneRoundWhileSerialReadsCostOnePerRead() throws Exception {
        DockerRequirement.check();
        try (var valkey = IntegrationContainers.valkey()) {
            valkey.start();
            try (var redis = TestRedis.connect("redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379));
                    var counter = new AccessCounter().count(redis)) {
                var template = redis.template();
                template.opsForValue().set("key", "value");
                for (int size : List.of(1, 10, 100)) {
                    var items = new ArrayList<Integer>();
                    for (int i = 0; i < size; i++) {
                        items.add(i);
                    }
                    long before = redis.rounds().count();
                    var counts = counter.during(() -> {
                        var results = RedisCalls.concurrently(
                                template, items, (commands, item) -> commands.get(RedisCalls.bytes("key")));
                        assertEquals(size, results.size());
                        results.forEach(result -> assertEquals("value", RedisCalls.text(result)));
                    });
                    assertEquals(size, counts.valkey());
                    assertEquals(1, redis.rounds().count() - before);
                }
                long before = redis.rounds().count();
                var serial = counter.during(() -> {
                    for (int i = 0; i < 3; i++) {
                        assertEquals("value", template.opsForValue().get("key"));
                    }
                });
                assertEquals(3, serial.valkey());
                assertEquals(3, redis.rounds().count() - before);

                before = redis.rounds().count();
                var combined = counter.during(() -> {
                    var pending = template.execute((RedisCallback<RedisFuture<byte[]>>) connection -> {
                        @SuppressWarnings("unchecked")
                        var commands = (RedisClusterAsyncCommands<byte[], byte[]>) connection.getNativeConnection();
                        return commands.get(RedisCalls.bytes("key"));
                    });
                    assertEquals("value", template.opsForValue().get("key"));
                    assertEquals("value", RedisCalls.text(pending.get()));
                });
                assertEquals(2, combined.valkey());
                assertEquals(1, redis.rounds().count() - before);
            }
        }
    }
}
