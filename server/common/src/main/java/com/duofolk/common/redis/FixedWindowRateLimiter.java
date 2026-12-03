package com.duofolk.common.redis;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Objects;

public final class FixedWindowRateLimiter {
    private static final Logger LOG = LoggerFactory.getLogger(FixedWindowRateLimiter.class);
    private final RateLimitStore shared;
    private final RateLimitStore localFallback;
    private final long windowSeconds;
    private final long limit;

    public FixedWindowRateLimiter(RateLimitStore shared, RateLimitStore localFallback, long windowSeconds, long limit) {
        if (windowSeconds <= 0 || limit <= 0) {
            throw new IllegalArgumentException("window and limit must be positive");
        }
        this.shared = Objects.requireNonNull(shared);
        this.localFallback = Objects.requireNonNull(localFallback);
        this.windowSeconds = windowSeconds;
        this.limit = limit;
    }

    public RateLimitDecision check(String key, Instant now) {
        try {
            return decide(shared.increment(key, now, windowSeconds), now);
        } catch (RuntimeException unavailable) {
            // Redis is down: each replica limits on its own until it is back.
            LOG.warn("Shared rate limit unavailable; using the local limit", unavailable);
            return decide(localFallback.increment(key, now, windowSeconds), now);
        }
    }

    private RateLimitDecision decide(long count, Instant now) {
        long retry = count <= limit ? 0 : windowSeconds - Math.floorMod(now.getEpochSecond(), windowSeconds);
        return new RateLimitDecision(count <= limit, count, count <= limit ? 0 : Math.max(1, retry));
    }
}
