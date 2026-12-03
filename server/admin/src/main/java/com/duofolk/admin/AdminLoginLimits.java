package com.duofolk.admin;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.redis.LoginLockout;
import com.duofolk.common.redis.RateLimitStore;
import com.duofolk.common.redis.ScriptedRedis;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

@Component
class AdminLoginLimits {
    private static final long IP_WINDOW_SECONDS = 900;

    private final ScriptedRedis redis;
    private final RateLimitStore rates;
    private final LoginLockout logins;
    private final long ipLimit;

    public AdminLoginLimits(
            ScriptedRedis redis,
            RateLimitStore rates,
            @Value("${duofolk.admin.login-lockout.max-failures}") int maxFailures,
            @Value("${duofolk.admin.login-lockout.minutes}") int lockMinutes,
            @Value("${duofolk.admin.login-ip-limit}") long ipLimit) {
        if (ipLimit < 1) {
            throw new IllegalArgumentException("duofolk.admin.login-ip-limit must be positive");
        }
        this.redis = redis;
        this.rates = rates;
        this.logins = new LoginLockout(redis, "admin", maxFailures, Duration.ofMinutes(lockMinutes));
        this.ipLimit = ipLimit;
    }

    void check(String username, String ip) {
        long locked = logins.lockedSeconds(subject(username));
        if (locked > 0) {
            throw limited(locked);
        }
        Instant now = Instant.now();
        long hits = redis.execute(
                r -> rates.increment("admin:login-ip:" + AdminSessions.digest(ip), now, IP_WINDOW_SECONDS));
        if (hits > ipLimit) {
            throw limited(IP_WINDOW_SECONDS - Math.floorMod(now.getEpochSecond(), IP_WINDOW_SECONDS));
        }
    }

    void failed(String username) {
        logins.failed(subject(username));
    }

    void succeeded(String username) {
        logins.succeeded(subject(username));
    }

    private static String subject(String username) {
        return username.isBlank() ? "<empty>" : username;
    }

    private static ApiException limited(long seconds) {
        return new ApiException(ErrorCode.RATE_LIMITED, "Please retry later", Map.of("retryAfterSeconds", seconds));
    }
}
