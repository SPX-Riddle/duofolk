package com.duofolk.user.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

public interface SessionStore {
    /** Called only while holding the authoritative account row lock. */
    String prepare(String userId, long authorizationVersion, Duration ttl);

    void put(SessionRecord session);

    /**
     * Creates the session in one step: the guard is used or created, and the session is written only when
     * the guard still names {@code authorizationVersion}. Returns the generation the session belongs to.
     */
    default String create(SessionRecord session, long authorizationVersion, Duration ttl) {
        String generation = prepare(session.userId(), authorizationVersion, ttl);
        put(session);
        return generation;
    }

    Optional<SessionRecord> get(String sessionId);

    /** Like {@link #get} for an active request, and extends the idle expiry in the same step. */
    Optional<SessionRecord> touch(String sessionId, Instant now, Duration ttl);

    boolean renew(String sessionId, String generation, Instant now, Duration ttl);

    void delete(String sessionId);
}
