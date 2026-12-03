package com.duofolk.user.auth;

import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.web.CommonExceptionHandler;
import com.duofolk.user.account.InMemoryUserAccountRepository;
import com.duofolk.user.account.UserIdGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthCookieTest {
    @Test
    void ordinaryValidationErrorsUseTheProtocolEnvelopeAndHttp200() {
        var response = new CommonExceptionHandler().invalid(new IllegalArgumentException("email is invalid"));
        assertEquals(200, response.getStatusCode().value());
        assertEquals(ErrorCode.INVALID_ARGUMENT.code(), response.getBody().code());
    }

    @Test
    void successfulRegistrationUsesTheProtocolResponseAndDeploymentCookieScope() {
        for (String prefix : List.of("", "/nested/chat")) {
            for (String scheme : List.of("http", "https")) {
                var accounts = new InMemoryUserAccountRepository();
                var sessions = new SessionService(new InMemorySessionStore(), Duration.ofDays(30));
                var auth = new AuthService(
                        accounts,
                        new EmailCodeService(new InMemoryEmailCodeStore()),
                        NoOpPasswordEncoder.getInstance(),
                        sessions,
                        new UserIdGenerator(),
                        new AccountSessionCoordinator(sessions, new AccountSessionTransactions(accounts, null, null)));
                var controller = new AuthController(auth, null, null, prefix, scheme + "://example.org" + prefix, 30);
                var response = controller.registered(auth.register(
                        "user@example.org",
                        auth.issueEmailCode("user@example.org", "register"),
                        "password-123",
                        "User"));
                assertEquals(200, response.getStatusCode().value());
                assertEquals(200, response.getBody().code());
                String cookie = response.getHeaders().getFirst("Set-Cookie");
                assertTrue(cookie.contains("HttpOnly"));
                assertTrue(cookie.contains("SameSite=Lax"));
                assertTrue(cookie.contains("Path=" + (prefix.isEmpty() ? "/" : prefix) + ";"));
                assertEquals(scheme.equals("https"), cookie.contains("Secure"));
            }
        }
    }
}
