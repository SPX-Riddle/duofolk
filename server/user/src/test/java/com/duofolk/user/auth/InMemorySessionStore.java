package com.duofolk.user.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Unit-test fixture; production has no in-memory session fallback. */
public final class InMemorySessionStore implements SessionStore {
    private final Map<String, SessionRecord> sessions = new ConcurrentHashMap<>();
    private final Map<String, String> guards = new ConcurrentHashMap<>();

    public String prepare(String userId, long version, Duration ttl) {
        return guards.computeIfAbsent(userId, ignored -> "active:" + version + ":" + UUID.randomUUID());
    }

    public void put(SessionRecord session) {
        sessions.put(session.sessionId(), session);
    }

    public Optional<SessionRecord> get(String id) {
        return Optional.ofNullable(sessions.get(id));
    }

    public synchronized Optional<SessionRecord> touch(String id, Instant now, Duration ttl) {
        var previous = sessions.get(id);
        return previous != null && renew(id, previous.generation(), now, ttl) ? get(id) : Optional.empty();
    }

    public synchronized boolean renew(String id, String generation, Instant now, Duration ttl) {
        var previous = sessions.get(id);
        if (previous == null || !previous.generation().equals(generation) || !previous.activeAt(now)) {
            return false;
        }
        sessions.put(
                id,
                new SessionRecord(
                        id,
                        previous.userId(),
                        generation,
                        previous.authorizationVersion(),
                        previous.createdAt(),
                        now,
                        now.plus(ttl)));
        return true;
    }

    public void delete(String id) {
        sessions.remove(id);
    }
}
