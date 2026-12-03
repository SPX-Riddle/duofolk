package com.duofolk.user.auth;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

@Component
public class EmailCodeService {
    private final EmailCodeStore store;
    private final SecureRandom random;

    @Autowired
    public EmailCodeService(EmailCodeStore store) {
        this(store, new SecureRandom());
    }

    EmailCodeService(EmailCodeStore store, SecureRandom random) {
        this.store = store;
        this.random = random;
    }

    public String issue(String email, String purpose, Instant now) {
        requirePurpose(purpose);
        String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        store.put(new Entry(normalize(email), purpose, digest(code), 0, now.plusSeconds(600)));
        return code;
    }

    public boolean verify(String email, String purpose, String code, Instant now) {
        requirePurpose(purpose);
        return store.consume(normalize(email), purpose, digest(Objects.toString(code, "")), now);
    }

    public void cancel(String email, String purpose, String code) {
        store.cancel(normalize(email), purpose, digest(code));
    }

    public static void requirePurpose(String purpose) {
        if (!Set.of("register", "resetPassword").contains(Objects.toString(purpose, ""))) {
            throw new IllegalArgumentException("Unsupported email code purpose");
        }
    }

    private static String normalize(String email) {
        return Objects.requireNonNull(email).trim().toLowerCase(Locale.ROOT);
    }

    static byte[] digest(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public record Entry(String email, String purpose, byte[] digest, int failedAttempts, Instant expiresAt) {
        Entry withAttempts(int attempts) {
            return new Entry(email, purpose, digest, attempts, expiresAt);
        }
    }

    public interface EmailCodeStore {
        void put(Entry entry);

        Optional<Entry> get(String email, String purpose);

        void delete(String email, String purpose);

        default boolean consume(String email, String purpose, byte[] digest, Instant now) {
            synchronized (this) {
                var entry = get(email, purpose).orElse(null);
                if (entry == null || !entry.expiresAt().isAfter(now)) {
                    return false;
                }
                if (MessageDigest.isEqual(entry.digest(), digest)) {
                    delete(email, purpose);
                    return true;
                }
                if (entry.failedAttempts() + 1 >= 5) {
                    delete(email, purpose);
                } else {
                    put(entry.withAttempts(entry.failedAttempts() + 1));
                }
                return false;
            }
        }

        default void cancel(String email, String purpose, byte[] digest) {
            synchronized (this) {
                if (get(email, purpose)
                        .filter(e -> MessageDigest.isEqual(e.digest(), digest))
                        .isPresent()) {
                    delete(email, purpose);
                }
            }
        }
    }
}
