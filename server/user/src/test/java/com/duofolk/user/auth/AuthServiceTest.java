package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.user.account.InMemoryUserAccountRepository;
import com.duofolk.user.account.UserAccountRepository;
import com.duofolk.user.account.UserIdGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthServiceTest {
    @Test
    void aConcurrentDuplicateInsertMeansTheEmailIsTaken() {
        var memory = new InMemoryUserAccountRepository();
        var inserts = new AtomicInteger();
        var accounts = (UserAccountRepository) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class[] {UserAccountRepository.class}, (proxy, method, args) -> {
                    if (method.getName().equals("insert") && inserts.getAndIncrement() == 0) {
                        throw new DuplicateKeyException("email registered concurrently");
                    }
                    return method.invoke(memory, args);
                });
        var sessions = new SessionService(new InMemorySessionStore(), Duration.ofDays(30));
        var codes = new EmailCodeService(new InMemoryEmailCodeStore());
        var service = new AuthService(
                accounts,
                codes,
                NoOpPasswordEncoder.getInstance(),
                sessions,
                new UserIdGenerator(),
                new AccountSessionCoordinator(sessions, new AccountSessionTransactions(accounts, null, null)));
        String code = service.issueEmailCode("collision@example.org", "register");
        var error = assertThrows(
                ApiException.class, () -> service.register("collision@example.org", code, "password123", "Owner"));
        assertEquals("EMAIL_ALREADY_REGISTERED", error.error().name());
        assertEquals(1, inserts.get());
    }

    @Test
    void registersVerifiesAndAuthenticatesOneAccount() {
        InMemoryUserAccountRepository accounts = new InMemoryUserAccountRepository();
        var sessions = new SessionService(new InMemorySessionStore(), Duration.ofDays(30));
        AuthService service = new AuthService(
                accounts,
                new EmailCodeService(new InMemoryEmailCodeStore()),
                NoOpPasswordEncoder.getInstance(),
                sessions,
                new UserIdGenerator(),
                new AccountSessionCoordinator(sessions, new AccountSessionTransactions(accounts, null, null)));

        String code = service.issueEmailCode(" Test@Example.com ", "register");
        AuthService.RegistrationResult registered =
                service.register("test@example.com", code, "password-123", "Test User");

        assertEquals("test@example.com", registered.account().email());
        assertTrue(registered.account().id() >= 10_000, "user IDs come from the user ID sequence");
        assertEquals(
                registered.account().id(),
                service.requireSession(registered.session().sessionId()).id());
    }

    @Test
    void rejectsWrongEmailCodeAndDuplicateEmail() {
        InMemoryUserAccountRepository accounts = new InMemoryUserAccountRepository();
        var sessions = new SessionService(new InMemorySessionStore(), Duration.ofDays(30));
        AuthService service = new AuthService(
                accounts,
                new EmailCodeService(new InMemoryEmailCodeStore()),
                NoOpPasswordEncoder.getInstance(),
                sessions,
                new UserIdGenerator(),
                new AccountSessionCoordinator(sessions, new AccountSessionTransactions(accounts, null, null)));

        String code = service.issueEmailCode("a@example.com", "register");
        assertThrows(RuntimeException.class, () -> service.register("a@example.com", "000000", "password-123", "A"));
        service.register("a@example.com", code, "password-123", "A");
        assertThrows(RuntimeException.class, () -> service.issueEmailCode("a@example.com", "register"));
    }
}
