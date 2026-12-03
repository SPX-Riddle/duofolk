package com.duofolk.user.auth;

import com.duofolk.user.TestRateLimits;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AuthRateLimitPropertiesTest {
    @Test
    void applicationYmlDefinesEveryDimensionTheServiceChecks() {
        assertEquals(
                Set.of(
                        "authenticated",
                        "challenge-ip",
                        "email-day",
                        "email-ip",
                        "friend-request",
                        "login-ip",
                        "onboard-ip",
                        "password-reset-ip",
                        "register-ip",
                        "user-search",
                        "ws-ticket"),
                TestRateLimits.configured().rateLimits().keySet());
    }

    @Test
    void aDimensionWithoutAConfiguredLimitFailsInsteadOfFallingBackToACodeDefault() {
        var limits = new AuthRateLimitProperties(Map.of("login-ip", 50L));
        assertEquals(50, limits.limit("login-ip"));
        assertThrows(IllegalStateException.class, () -> limits.limit("ws-ticket"));
    }

    @Test
    void limitsOutsideTheSupportedRangeAreRejectedAtStartup() {
        assertThrows(IllegalArgumentException.class, () -> new AuthRateLimitProperties(Map.of("login-ip", 0L)));
        assertThrows(IllegalArgumentException.class, () -> new AuthRateLimitProperties(Map.of("login-ip", 100_001L)));
    }
}
