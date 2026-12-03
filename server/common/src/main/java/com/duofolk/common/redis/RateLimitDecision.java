package com.duofolk.common.redis;

public record RateLimitDecision(boolean allowed, long count, long retryAfterSeconds) {}
