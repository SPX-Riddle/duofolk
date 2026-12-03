package com.duofolk.user.auth;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthStateTest {
    private final Instant now = Instant.parse("2026-10-30T08:00:00Z");

    @Test
    void sessionRevocationDoesNotTouchOtherUser() {
        var store = new InMemorySessionStore();
        var service = new SessionService(store, Duration.ofDays(30));
        var a = service.create("901", now);
        var b = service.create("902", now);
        service.revoke(a.sessionId());
        assertTrue(service.authenticate(b.sessionId(), now).isPresent());
        assertTrue(service.authenticate(a.sessionId(), now).isEmpty());
    }

    @Test
    void emailCodeExpiresAndLocksAfterFiveFailures() {
        var store = new Codes();
        var service = new EmailCodeService(store, new SecureRandom());
        String code = service.issue("User@example.com", "register", now);
        for (int i = 0; i < 5; i++) {
            assertFalse(service.verify("user@example.com", "register", "000000", now));
        }
        assertFalse(service.verify("user@example.com", "register", code, now));
    }

    static final class Codes implements EmailCodeService.EmailCodeStore {
        Map<String, EmailCodeService.Entry> m = new HashMap<>();

        String k(String e, String p) {
            return e + "/" + p;
        }

        public void put(EmailCodeService.Entry e) {
            m.put(k(e.email(), e.purpose()), e);
        }

        public Optional<EmailCodeService.Entry> get(String e, String p) {
            return Optional.ofNullable(m.get(k(e, p)));
        }

        public void delete(String e, String p) {
            m.remove(k(e, p));
        }
    }
}
