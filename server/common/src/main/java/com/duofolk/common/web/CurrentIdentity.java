package com.duofolk.common.web;

import java.time.Instant;
import java.util.Objects;

/** The signed identity of a request; {@code sessionGeneration} is set for human sessions only. */
public record CurrentIdentity(
        String subjectId,
        SubjectType subjectType,
        String ownerId,
        CredentialKind credentialKind,
        String credentialId,
        Instant expiresAt,
        String sessionGeneration,
        long statusVersion) {
    public CurrentIdentity {
        Objects.requireNonNull(subjectId);
        Objects.requireNonNull(subjectType);
        Objects.requireNonNull(credentialKind);
        Objects.requireNonNull(expiresAt);
    }

    /** An identity without a session generation or authorization version, as administrators and tests build one. */
    public CurrentIdentity(
            String subjectId,
            SubjectType subjectType,
            String ownerId,
            CredentialKind credentialKind,
            String credentialId,
            Instant expiresAt) {
        this(subjectId, subjectType, ownerId, credentialKind, credentialId, expiresAt, null, 0);
    }

    public enum SubjectType {
        HUMAN,
        AGENT,
        ADMIN
    }

    public enum CredentialKind {
        HUMAN_SESSION,
        AGENT_TOKEN,
        ADMIN_SESSION,
        INTERNAL
    }
}
