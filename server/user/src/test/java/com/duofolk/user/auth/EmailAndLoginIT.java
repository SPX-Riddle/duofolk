package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestRedis;
import com.duofolk.user.TestRateLimits;
import com.duofolk.user.account.InMemoryUserAccountRepository;
import com.duofolk.user.account.UserIdGenerator;
import com.duofolk.user.api.AuthenticationRequest;
import com.duofolk.user.mail.DevelopmentMailSender;
import com.duofolk.user.mail.MailDelivery;
import com.duofolk.user.mail.SmtpMailSender;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import org.testcontainers.containers.GenericContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EmailAndLoginIT {
    private GenericContainer<?> container;
    private ScriptedRedis redis;
    private TestRedis redisConnection;
    private RedisEmailCodeStore store;
    private EmailCodeService codes;
    private AuthRateLimits rates;
    private final AtomicLong ids = new AtomicLong(200000);

    @BeforeAll
    void start() {
        DockerRequirement.check();
        container = IntegrationContainers.valkey();
        container.start();
        redisConnection = TestRedis.connect("redis://" + container.getHost() + ":" + container.getMappedPort(6379));
        redis = new ScriptedRedis(redisConnection.template(), RedisSessionStore::unavailable);
        store = new RedisEmailCodeStore(redis);
        codes = new EmailCodeService(store);
        rates = TestRateLimits.of(redis);
    }

    @AfterAll
    void close() {
        if (redis != null) {
            redisConnection.close();
        }
        if (container != null) {
            container.stop();
        }
    }

    private String email() {
        return "user" + ids.incrementAndGet() + "@example.org";
    }

    @Test
    void httpRateIsSharedAcrossSessionsButInternalRechecksDoNotConsumeIt() throws Exception {
        long second = Instant.now().getEpochSecond() % 60;
        if (second > 55) {
            Thread.sleep((61 - second) * 1000);
        }
        var configured = TestRateLimits.of(redis, Map.of("authenticated", 1L));
        var sessions = new SessionService(new InMemorySessionStore(), Duration.ofDays(30));
        String userId = Long.toString(ids.incrementAndGet());
        var first = sessions.create(userId, Instant.now());
        var secondDevice = sessions.create(userId, Instant.now());
        var authentication = new CredentialAuthentication(sessions, null, configured);
        var http = new AuthenticationRequest("humanSession", first.sessionId(), false, true);
        authentication.authenticate(http);
        assertDoesNotThrow(
                () -> authentication.authenticate(new AuthenticationRequest("humanSession", first.sessionId())));
        assertEquals(
                ErrorCode.RATE_LIMITED,
                assertThrows(
                                ApiException.class,
                                () -> authentication.authenticate(new AuthenticationRequest(
                                        "humanSession", secondDevice.sessionId(), false, true)))
                        .error());
    }

    @Test
    void atomicCodeConsumptionAndFailedAttemptLimitSurviveMultipleInstances() throws Exception {
        String email = email();
        String code = codes.issue(email, "register", Instant.now());
        assertFalse(redis.execute(c -> c.template()
                        .<String, String>opsForHash()
                        .entries(RedisEmailCodeStore.keys(email, "register")[0]))
                .containsValue(code));
        var start = new CountDownLatch(1);
        var accepted = new AtomicInteger();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new ArrayList<Future<?>>();
            for (int i = 0; i < 12; i++) {
                tasks.add(workers.submit(() -> {
                    start.await();
                    if (new EmailCodeService(new RedisEmailCodeStore(redis))
                            .verify(email, "register", code, Instant.now())) {
                        accepted.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var task : tasks) {
                task.get(5, TimeUnit.SECONDS);
            }
        }
        assertEquals(1, accepted.get());
        String locked = email();
        String correct = codes.issue(locked, "register", Instant.now());
        for (int i = 0; i < 5; i++) {
            assertFalse(codes.verify(locked, "register", "wrong", Instant.now()));
        }
        assertFalse(codes.verify(locked, "register", correct, Instant.now()));
        String expired = email();
        String old = codes.issue(expired, "register", Instant.now().minusSeconds(601));
        assertFalse(codes.verify(expired, "register", old, Instant.now()));
    }

    @Test
    void cooldownIsSharedByPurposesAndFailedSendReleasesOnlyItsOwnCode() {
        String email = email();
        String old = codes.issue(email, "register", Instant.now());
        assertEquals(
                ErrorCode.RATE_LIMITED,
                assertThrows(ApiException.class, () -> codes.issue(email, "resetPassword", Instant.now()))
                        .error());
        codes.cancel(email, "register", old);
        String fresh = codes.issue(email, "register", Instant.now());
        codes.cancel(email, "register", old);
        assertTrue(codes.verify(email, "register", fresh, Instant.now()));
    }

    @Test
    void smtpDeliversLocalizedMessagesAndFailureAllowsImmediateRetry() throws Exception {
        var smtp = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP));
        smtp.start();
        try {
            var sender = new JavaMailSenderImpl();
            sender.setHost("127.0.0.1");
            sender.setPort(smtp.getSmtp().getPort());
            sender.setDefaultEncoding("UTF-8");
            var mail = new SmtpMailSender(sender, "no-reply@example.org");
            String englishRecipient = email();
            String chineseRecipient = email();
            mail.send(englishRecipient, "register", "123456", "en");
            mail.send(chineseRecipient, "resetPassword", "654321", "zh-CN");
            assertTrue(smtp.waitForIncomingEmail(3000, 2));
            var english = smtp.getReceivedMessages()[0];
            assertEquals("[duofolk] Registration code", english.getSubject());
            assertEquals("""
                    You are registering a duofolk account.

                    Verification code: 123456
                    It expires in 10 minutes. Do not share it with anyone.
                    If this was not you, ignore this email.
                    """.stripTrailing(), normalize(english.getContent()));
            var chinese = smtp.getReceivedMessages()[1];
            assertEquals("[duofolk] 找回密码验证码", chinese.getSubject());
            assertEquals("""
                    你正在找回 duofolk 账号的密码。

                    验证码：654321
                    10 分钟内有效，请勿向他人泄露。
                    如果你没有发起此操作，请忽略此邮件。
                    """.stripTrailing(), normalize(chinese.getContent()));
            assertFalse(mail.development());
        } finally {
            smtp.stop();
        }
        var accounts = new InMemoryUserAccountRepository();
        var delivery = new AtomicInteger();
        MailDelivery failing = new MailDelivery() {
            public boolean development() {
                return false;
            }

            public void send(String email, String purpose, String code, String language) {
                delivery.incrementAndGet();
                throw new ApiException(ErrorCode.UNAVAILABLE, "SMTP failed");
            }
        };
        var entry = entry(accounts, failing, (a, i, t) -> {});
        String email = email();
        assertEquals(
                ErrorCode.UNAVAILABLE,
                assertThrows(ApiException.class, () -> entry.sendCode(email, "register", "en", "send-ip", null))
                        .error());
        assertEquals(
                ErrorCode.UNAVAILABLE,
                assertThrows(ApiException.class, () -> entry.sendCode(email, "register", "en", "send-ip", null))
                        .error());
        assertEquals(2, delivery.get());
        assertTrue(store.get(email, "register").isEmpty());
        String unknown = email();
        assertEquals(
                20020,
                assertThrows(ApiException.class, () -> entry.sendCode(unknown, "resetPassword", "en", "reset-ip", null))
                        .error()
                        .code());
        assertEquals(2, delivery.get(), "Unknown reset address must not receive mail");
    }

    @Test
    void eleventhFailedLoginIsLockedAndPublicEntriesInvokeVerification() {
        var accounts = new InMemoryUserAccountRepository();
        var verified = new ArrayList<String>();
        var entry = entry(accounts, new DevelopmentMailSender(), (a, i, t) -> verified.add(a));
        String email = email();
        for (int i = 0; i < 10; i++) {
            assertEquals(
                    ErrorCode.CREDENTIAL_INVALID,
                    assertThrows(ApiException.class, () -> entry.login(email, "incorrect", "login-ip", null))
                            .error());
        }
        var error = assertThrows(ApiException.class, () -> entry.login(email, "incorrect", "login-ip", null));
        assertEquals(ErrorCode.RATE_LIMITED, error.error());
        assertTrue(((Number) ((Map<?, ?>) error.data()).get("retryAfterSeconds")).longValue() > 0);
        String unknown = email();
        assertThrows(ApiException.class, () -> entry.sendCode(unknown, "resetPassword", "en", "verify-ip", null));
        assertTrue(verified.contains("login"));
        assertTrue(verified.contains("emailCode"));
        assertEquals("zh-CN", AuthenticationEntryPoints.language("zh-CN, en;q=0.5"));
        assertEquals("en", AuthenticationEntryPoints.language("fr-FR"));
        assertEquals("en", AuthenticationEntryPoints.language("en;q=1,zh-CN;q=0.5"));
    }

    @Test
    void redisChallengesExpireAndAreSingleUseAcrossInstances() {
        var issuer = new ArithmeticVerification(
                new ArithmeticVerification.RedisChallengeStore(redis), true, Duration.ofMinutes(2));
        var other = new ArithmeticVerification(
                new ArithmeticVerification.RedisChallengeStore(redis), true, Duration.ofMinutes(2));
        var issued = issuer.issue("emailCode");
        long ttl = redis.execute(c -> c.template()
                .getExpire(
                        ArithmeticVerification.RedisChallengeStore.key(
                                issued.challenge().challengeId()),
                        TimeUnit.MILLISECONDS));
        assertTrue(ttl > 0 && ttl <= Duration.ofMinutes(2).toMillis());
        String token = issued.challenge().challengeId() + "." + issued.answer();
        other.verify("emailCode", token);
        assertEquals(
                20019,
                assertThrows(ApiException.class, () -> issuer.verify("emailCode", token))
                        .error()
                        .code());
    }

    private AuthenticationEntryPoints entry(
            InMemoryUserAccountRepository accounts, MailDelivery mail, HumanVerification verification) {
        var sessions = new SessionService(new InMemorySessionStore(), Duration.ofDays(30));
        var auth = new AuthService(
                accounts,
                codes,
                NoOpPasswordEncoder.getInstance(),
                sessions,
                new UserIdGenerator(),
                new AccountSessionCoordinator(sessions, new AccountSessionTransactions(accounts, null, null)));
        return new AuthenticationEntryPoints(auth, accounts, codes, rates, mail, verification);
    }

    private static String normalize(Object content) {
        return content.toString().replace("\r\n", "\n").stripTrailing();
    }
}
