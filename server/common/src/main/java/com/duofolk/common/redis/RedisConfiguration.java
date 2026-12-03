package com.duofolk.common.redis;

import io.lettuce.core.ClientOptions;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Redis support shared by every service, on top of Spring Boot's Redis auto-configuration
 * ({@code spring.data.redis.*}). A service replaces a bean by declaring its own, for example a
 * {@link ScriptedRedis} that reports failures with its own error code.
 */
@AutoConfiguration(afterName = "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration")
@ConditionalOnClass({StringRedisTemplate.class, LettuceClientOptionsBuilderCustomizer.class})
public class RedisConfiguration {
    /**
     * Fail commands at once while disconnected. Sessions and limits must report Redis as unavailable
     * instead of queueing requests until the connection returns.
     */
    @Bean
    LettuceClientOptionsBuilderCustomizer duofolkRedisClientOptions() {
        return builder -> builder.disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS);
    }

    @Bean
    @ConditionalOnBean(StringRedisTemplate.class)
    @ConditionalOnMissingBean
    ScriptedRedis scriptedRedis(StringRedisTemplate redis) {
        return new ScriptedRedis(redis);
    }

    @Bean
    @ConditionalOnBean(StringRedisTemplate.class)
    @ConditionalOnMissingBean(RateLimitStore.class)
    RedisRateLimitStore redisRateLimitStore(StringRedisTemplate redis) {
        return new RedisRateLimitStore(redis);
    }

    @Bean
    @ConditionalOnBean(StringRedisTemplate.class)
    @ConditionalOnMissingBean(DistributedLock.LockStore.class)
    RedisLockStore redisLockStore(StringRedisTemplate redis) {
        return new RedisLockStore(redis);
    }

    @Bean
    @ConditionalOnBean(StringRedisTemplate.class)
    @ConditionalOnMissingBean
    LockedTask lockedTask(DistributedLock.LockStore store) {
        return new LockedTask(new DistributedLock(store));
    }
}
