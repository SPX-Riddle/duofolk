package com.duofolk.common.test;

import io.lettuce.core.ClientOptions;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

/** A Redis connection configured like the services' (see RedisConfiguration), for tests without Spring. */
public final class TestRedis implements AutoCloseable {
    private final LettuceConnectionFactory factory;
    private final StringRedisTemplate template;

    private TestRedis(LettuceConnectionFactory factory) {
        this.factory = factory;
        this.template = new StringRedisTemplate(factory);
    }

    public static TestRedis connect(String url) {
        var server = LettuceConnectionFactory.createRedisConfiguration(url);
        var client = LettuceClientConfiguration.builder()
                .commandTimeout(Duration.ofSeconds(1))
                .clientOptions(ClientOptions.builder()
                        .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                        .build())
                .build();
        var factory = new LettuceConnectionFactory(server, client);
        factory.afterPropertiesSet();
        factory.start();
        return new TestRedis(factory);
    }

    public StringRedisTemplate template() {
        return template;
    }

    public LettuceConnectionFactory factory() {
        return factory;
    }

    @Override
    public void close() {
        factory.destroy();
    }
}
