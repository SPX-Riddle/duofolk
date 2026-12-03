package com.duofolk.common.redis;

import java.time.Instant;

public interface RateLimitStore {
    long increment(String key, Instant now, long windowSeconds);
}
