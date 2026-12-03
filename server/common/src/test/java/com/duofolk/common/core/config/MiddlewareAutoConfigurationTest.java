package com.duofolk.common.core.config;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.redis.LockedTask;
import com.duofolk.common.redis.RateLimitStore;
import com.duofolk.common.redis.RedisConfiguration;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.search.SearchConfiguration;
import com.duofolk.common.search.SearchIndexes;
import com.duofolk.common.test.TestElasticsearch;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MiddlewareAutoConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RedisConfiguration.class, SearchConfiguration.class));

    @Test
    void servicesGetTheSharedRedisAndSearchBeansOnlyWhenTheirClientExists() {
        runner.run(context -> {
            assertFalse(context.containsBean("scriptedRedis"));
            assertTrue(context.getBeansOfType(SearchIndexes.class).isEmpty());
        });
        runner.withBean(StringRedisTemplate.class, MiddlewareAutoConfigurationTest::template)
                .withBean(ElasticsearchClient.class, () -> TestElasticsearch.client("http://127.0.0.1:1"))
                .run(context -> {
                    context.getBean(ScriptedRedis.class);
                    context.getBean(RateLimitStore.class);
                    context.getBean(LockedTask.class);
                    context.getBean(SearchIndexes.class);
                });
    }

    @Test
    void aServiceReplacesScriptedRedisToChooseItsUnavailableError() {
        var own = new ScriptedRedis(template(), () -> new ApiException(ErrorCode.AUTH_SERVICE_UNAVAILABLE, "down"));
        runner.withBean(StringRedisTemplate.class, MiddlewareAutoConfigurationTest::template)
                .withBean(ScriptedRedis.class, () -> own)
                .run(context -> assertSame(own, context.getBean(ScriptedRedis.class)));
        var failure = assertThrows(
                ApiException.class,
                () -> own.execute(r -> {
                    throw new QueryTimeoutException("Redis timed out");
                }));
        assertEquals(ErrorCode.AUTH_SERVICE_UNAVAILABLE, failure.error());
    }

    @Test
    void redisAndElasticsearchStayOutOfHealthUnlessAServiceOptsIn() {
        var environment = new StandardEnvironment();
        new MiddlewareHealthDefaults().postProcessEnvironment(environment, null);
        assertEquals("false", environment.getProperty("management.health.redis.enabled"));
        assertEquals("false", environment.getProperty("management.health.elasticsearch.enabled"));
        System.setProperty("management.health.redis.enabled", "true");
        try {
            var overridden = new StandardEnvironment();
            new MiddlewareHealthDefaults().postProcessEnvironment(overridden, null);
            assertEquals("true", overridden.getProperty("management.health.redis.enabled"));
        } finally {
            System.clearProperty("management.health.redis.enabled");
        }
    }

    private static StringRedisTemplate template() {
        var factory = (RedisConnectionFactory) Proxy.newProxyInstance(
                RedisConnectionFactory.class.getClassLoader(),
                new Class<?>[] {RedisConnectionFactory.class},
                (proxy, method, args) -> {
                    throw new UnsupportedOperationException("No Redis in this test");
                });
        return new StringRedisTemplate(factory);
    }
}
