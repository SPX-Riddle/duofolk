package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.user.account.AccountAccess;
import com.duofolk.user.auth.dto.ChallengeView;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Set;
import java.util.regex.Pattern;

/** Single-use arithmetic image challenges; the answer stays on the server until it is consumed. */
@Component
public class ArithmeticVerification {
    private static final Set<String> ACTIONS = Set.of("emailCode");
    private static final Pattern TOKEN = Pattern.compile("([A-Za-z0-9_-]{16,64})\\.([0-9]{1,3})");
    private final ChallengeStore store;
    private final boolean enabled;
    private final SecureRandom random;
    private final Duration lifetime;

    @Autowired
    public ArithmeticVerification(
            ScriptedRedis redis,
            @Value("${duofolk.auth.human-verification}") String mode,
            @Value("${duofolk.auth.verification-seconds}") int seconds) {
        this(new RedisChallengeStore(redis), enabled(mode), Duration.ofSeconds(seconds));
    }

    private static boolean enabled(String configured) {
        String mode = configured.trim();
        if (!Set.of("arithmetic", "off").contains(mode)) {
            throw new IllegalStateException("duofolk.auth.human-verification must be arithmetic or off");
        }
        return "arithmetic".equals(mode);
    }

    public ArithmeticVerification(ChallengeStore store, boolean enabled, Duration lifetime) {
        this(store, enabled, lifetime, new SecureRandom());
    }

    ArithmeticVerification(ChallengeStore store, boolean enabled, Duration lifetime, SecureRandom random) {
        this.store = store;
        this.enabled = enabled;
        this.lifetime = lifetime;
        this.random = random;
    }

    public boolean enabled() {
        return enabled;
    }

    public Issued issue(String action) {
        if (!ACTIONS.contains(action)) {
            throw new IllegalArgumentException("Unsupported human verification action");
        }
        var question = question();
        byte[] id = new byte[18];
        random.nextBytes(id);
        String challengeId = Base64.getUrlEncoder().withoutPadding().encodeToString(id);
        store.put(challengeId, action + ":" + question.answer(), lifetime);
        String image = Base64.getEncoder().encodeToString(ChallengeImage.render(question.text(), random));
        return new Issued(new ChallengeView(challengeId, image, lifetime.toSeconds()), question.answer());
    }

    public void verify(String action, String token) {
        if (!enabled || !ACTIONS.contains(action)) {
            return;
        }
        var parsed = TOKEN.matcher(token == null ? "" : token);
        if (!parsed.matches()) {
            throw failed();
        }
        String expected = store.take(parsed.group(1));
        if (expected == null || !expected.equals(action + ":" + Integer.parseInt(parsed.group(2)))) {
            throw failed();
        }
    }

    Question question() {
        // Addition and subtraction within 10: easy for people, still stops scripted email-code requests.
        if (random.nextBoolean()) {
            int left = 1 + random.nextInt(9);
            int right = 1 + random.nextInt(10 - left);
            return new Question(left + "+" + right + "=?", left + right);
        }
        int left = 1 + random.nextInt(10);
        int right = 1 + random.nextInt(left);
        return new Question(left + "-" + right + "=?", left - right);
    }

    private static ApiException failed() {
        return AccountAccess.fail(ProtocolError.HUMAN_VERIFICATION_FAILED, "Human verification failed");
    }

    record Question(String text, int answer) {}

    /** The answer is exposed to the caller only for development logging. */
    public record Issued(ChallengeView challenge, int answer) {}

    public interface ChallengeStore {
        void put(String id, String value, Duration lifetime);
        /** Returns and removes the value atomically, so each challenge allows one attempt. */
        String take(String id);
    }

    static final class RedisChallengeStore implements ChallengeStore {
        private final ScriptedRedis redis;

        RedisChallengeStore(ScriptedRedis redis) {
            this.redis = redis;
        }

        static String key(String id) {
            return "user:human-challenge:" + id;
        }

        @Override
        public void put(String id, String value, Duration lifetime) {
            redis.execute(c -> {
                c.template().opsForValue().set(key(id), value, lifetime);
                return null;
            });
        }

        @Override
        public String take(String id) {
            return redis.execute(c -> c.template().opsForValue().getAndDelete(key(id)));
        }
    }
}
