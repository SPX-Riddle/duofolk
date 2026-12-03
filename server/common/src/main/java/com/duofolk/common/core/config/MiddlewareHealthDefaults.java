package com.duofolk.common.core.config;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

/**
 * Keeps Redis and Elasticsearch out of every service's health. An outage of either only makes the features that
 * use it report "temporarily unavailable"; it must not take the whole service out of rotation. The defaults have
 * the lowest precedence, so a service's own configuration still wins.
 */
public final class MiddlewareHealthDefaults implements EnvironmentPostProcessor {
    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        environment
                .getPropertySources()
                .addLast(new MapPropertySource(
                        "duofolkMiddlewareHealthDefaults",
                        Map.of(
                                "management.health.redis.enabled", "false",
                                "management.health.elasticsearch.enabled", "false")));
    }
}
