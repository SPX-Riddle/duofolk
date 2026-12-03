package com.duofolk.user.auth;

import java.time.Instant;

public record SessionRecord(
        String sessionId,
        String userId,
        String generation,
        long authorizationVersion,
        Instant createdAt,
        Instant lastActiveAt,
        Instant expiresAt) {
    public boolean activeAt(Instant now) {
        return expiresAt.isAfter(now);
    }

    @Override
    public String toString() {
        return "SessionRecord[userId=" + userId + ", sessionId=redacted]";
    }
}
