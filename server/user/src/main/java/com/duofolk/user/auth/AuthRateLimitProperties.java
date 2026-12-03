package com.duofolk.user.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Map;

/** Requests allowed per window for each rate-limit dimension, from {@code duofolk.auth.rate-limits}. */
@ConfigurationProperties("duofolk.auth")
public record AuthRateLimitProperties(Map<String, Long> rateLimits) {
    private static final long MAXIMUM = 100_000;

    public AuthRateLimitProperties {
        rateLimits = rateLimits == null ? Map.of() : Map.copyOf(rateLimits);
        rateLimits.forEach((dimension, limit) -> {
            if (limit < 1 || limit > MAXIMUM) {
                throw new IllegalArgumentException("Rate limit " + dimension + " must be 1.." + MAXIMUM);
            }
        });
    }

    public long limit(String dimension) {
        Long limit = rateLimits.get(dimension);
        if (limit == null) {
            throw new IllegalStateException("Missing duofolk.auth.rate-limits." + dimension);
        }
        return limit;
    }
}
