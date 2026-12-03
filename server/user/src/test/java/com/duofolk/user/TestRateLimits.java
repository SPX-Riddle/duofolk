package com.duofolk.user;

import com.duofolk.common.redis.RedisRateLimitStore;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.user.auth.AuthRateLimitProperties;
import com.duofolk.user.auth.AuthRateLimits;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** Rate limits as configured in the service's own application.yml, so tests never repeat the numbers. */
public final class TestRateLimits {
    private TestRateLimits() {}

    public static AuthRateLimitProperties configured() {
        return Binder.get(environment())
                .bind("duofolk.auth", AuthRateLimitProperties.class)
                .get();
    }

    private static StandardEnvironment environment() {
        var environment = new StandardEnvironment();
        try {
            for (var source :
                    new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))) {
                environment.getPropertySources().addLast(source);
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot read application.yml", failure);
        }
        return environment;
    }

    public static AuthRateLimits of(ScriptedRedis redis) {
        return of(redis, Map.of());
    }

    /** The configured limits with the given dimensions replaced. */
    public static AuthRateLimits of(ScriptedRedis redis, Map<String, Long> overrides) {
        var limits = new HashMap<>(configured().rateLimits());
        limits.putAll(overrides);
        var environment = environment();
        return new AuthRateLimits(
                redis,
                new RedisRateLimitStore(redis.template()),
                new AuthRateLimitProperties(limits),
                environment.getRequiredProperty("duofolk.auth.login-lockout.max-failures", Integer.class),
                environment.getRequiredProperty("duofolk.auth.login-lockout.minutes", Integer.class));
    }
}
