package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.redis.FixedWindowRateLimiter;
import com.duofolk.common.redis.InMemoryRateLimitStore;
import com.duofolk.common.redis.LoginLockout;
import com.duofolk.common.redis.RateLimitStore;
import com.duofolk.common.redis.ScriptedRedis;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

@Component
public class AuthRateLimits {
    private final RateLimitStore shared;
    private final InMemoryRateLimitStore fallback = new InMemoryRateLimitStore();
    private final LoginLockout logins;
    private final AuthRateLimitProperties limits;

    public AuthRateLimits(
            ScriptedRedis redis,
            RateLimitStore shared,
            AuthRateLimitProperties limits,
            @Value("${duofolk.auth.login-lockout.max-failures}") int maxLoginFailures,
            @Value("${duofolk.auth.login-lockout.minutes}") int loginLockMinutes) {
        this.shared = shared;
        this.logins = new LoginLockout(redis, "user", maxLoginFailures, Duration.ofMinutes(loginLockMinutes));
        this.limits = limits;
    }

    /** One fixed window of one dimension, as the scripts that count it need to see it. */
    public record Slot(String prefix, long limit, long seconds) {
        /** The key of the window {@code now} falls in; every call in the window shares it. */
        public String key(Instant now) {
            return prefix + ":" + Math.floorDiv(now.getEpochSecond(), seconds);
        }

        public long remainingMillis(Instant now) {
            return seconds * 1000 - Math.floorMod(now.toEpochMilli(), seconds * 1000);
        }

        public void enforce(long count, Instant now) {
            if (count > limit) {
                long retry = seconds - Math.floorMod(now.getEpochSecond(), seconds);
                throw limited(Math.max(1, retry));
            }
        }
    }

    public void check(String dimension, String subject, long seconds) {
        var slot = slot(dimension, subject, seconds);
        var decision =
                new FixedWindowRateLimiter(shared, fallback, seconds, slot.limit()).check(slot.prefix(), Instant.now());
        if (!decision.allowed()) {
            throw limited(decision.retryAfterSeconds());
        }
    }

    /** A dimension keyed by a hash that cannot name a user. */
    public Slot slot(String dimension, String subject, long seconds) {
        return new Slot(
                "user:rate:" + dimension + ":{" + RedisSessionStore.digest(subject) + "}",
                limits.limit(dimension),
                seconds);
    }

    /**
     * A dimension charged for one user. The key carries the user's ID as its hash tag, so a script that
     * reads the user's session record and counts this window touches one Redis Cluster slot.
     */
    public Slot userSlot(String dimension, String userId, long seconds) {
        return new Slot("user:rate:{" + userId + "}:" + dimension, limits.limit(dimension), seconds);
    }

    /** Charges one user's window, in the key the combined authentication script counts. */
    public void chargeUser(String dimension, String userId, long seconds) {
        charge(userSlot(dimension, userId, seconds));
    }

    /** Charges a slot without reading anything else; for stores whose script cannot count for it. */
    public void charge(Slot slot) {
        var decision = new FixedWindowRateLimiter(shared, fallback, slot.seconds(), slot.limit())
                .check(slot.prefix(), Instant.now());
        if (!decision.allowed()) {
            throw limited(decision.retryAfterSeconds());
        }
    }

    /** Rejects a locked subject and returns its failure count, so a success can skip a needless delete. */
    public long checkLoginLock(String email) {
        var state = logins.state(email);
        if (state.lockedSeconds() > 0) {
            throw limited(state.lockedSeconds());
        }
        return state.failures();
    }

    public void loginFailed(String email) {
        logins.failed(email);
    }

    public void loginSucceeded(String email, long failures) {
        if (failures > 0) {
            logins.succeeded(email);
        }
    }

    static ApiException limited(long seconds) {
        return new ApiException(ErrorCode.RATE_LIMITED, "Please retry later", Map.of("retryAfterSeconds", seconds));
    }
}
