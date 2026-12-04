package com.duofolk.common.test;

import io.lettuce.core.ClientOptions;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

/** A Redis connection configured like the services' (see RedisConfiguration), for tests without Spring. */
public final class TestRedis implements AutoCloseable {
    private final LettuceConnectionFactory factory;
    private final StringRedisTemplate template;
    private final RedisRounds rounds;

    private TestRedis(LettuceConnectionFactory factory, RedisRounds rounds) {
        this.factory = factory;
        this.template = new StringRedisTemplate(factory);
        this.rounds = rounds;
    }

    public static TestRedis connect(String url) {
        var server = LettuceConnectionFactory.createRedisConfiguration(url);
        var client = LettuceClientConfiguration.builder()
                .commandTimeout(Duration.ofSeconds(1))
                .clientOptions(ClientOptions.builder()
                        .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                        .build())
                .build();
        var rounds = new RedisRounds();
        var factory = new LettuceConnectionFactory(server, client) {
            @Override
            public RedisConnection getConnection() {
                return rounds.connection(super.getConnection());
            }
        };
        factory.afterPropertiesSet();
        factory.start();
        factory.getRequiredNativeClient().addListener(rounds);
        return new TestRedis(factory, rounds);
    }

    public StringRedisTemplate template() {
        return template;
    }

    public LettuceConnectionFactory factory() {
        return factory;
    }

    public RedisRounds rounds() {
        return rounds;
    }

    @Override
    public void close() {
        factory.destroy();
    }
}
