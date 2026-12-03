package com.duofolk.user.auth;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

@Component
public class SessionService {
    private final SessionStore store;
    private final SecureRandom random;
    private final Duration idleTimeout;

    @Autowired
    public SessionService(SessionStore store, @Value("${duofolk.auth.session-days}") int days) {
        this(store, Duration.ofDays(days));
    }

    public SessionService(SessionStore store, Duration idleTimeout) {
        this(store, new SecureRandom(), idleTimeout);
    }

    SessionService(SessionStore store, SecureRandom random, Duration idleTimeout) {
        this.store = Objects.requireNonNull(store);
        this.random = random;
        this.idleTimeout = idleTimeout;
    }

    public Duration idleTimeout() {
        return idleTimeout;
    }

    public SessionRecord create(String userId, Instant now) {
        return create(userId, 1, now);
    }

    public SessionRecord create(String userId, long authorizationVersion, Instant now) {
        // The owner prefix lets the store reach the session in one call; the random part is the secret.
        String id = RandomCredentials.create(userId + ".");
        var draft = new SessionRecord(id, userId, null, authorizationVersion, now, now, now.plus(idleTimeout));
        String generation = store.create(draft, authorizationVersion, idleTimeout);
        return new SessionRecord(id, userId, generation, authorizationVersion, now, now, now.plus(idleTimeout));
    }

    public Optional<SessionRecord> authenticate(String sessionId, Instant now) {
        if (sessionId == null || sessionId.isBlank() || sessionId.length() > 512) {
            return Optional.empty();
        }
        return store.get(sessionId).filter(s -> s.activeAt(now));
    }

    /** Authenticates an active request and renews the session with it. */
    public Optional<SessionRecord> authenticateActive(String sessionId, Instant now) {
        if (sessionId == null || sessionId.isBlank() || sessionId.length() > 512) {
            return Optional.empty();
        }
        return store.touch(sessionId, now, idleTimeout).filter(s -> s.activeAt(now));
    }

    public boolean renew(String sessionId, String generation, Instant now) {
        return store.renew(sessionId, generation, now, idleTimeout);
    }

    public void revoke(String sessionId) {
        store.delete(sessionId);
    }

    private byte[] randomBytes(int size) {
        byte[] value = new byte[size];
        random.nextBytes(value);
        return value;
    }
}
