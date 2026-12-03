package com.duofolk.user.api;

/** Credential ID is an opaque digest, never a reusable credential. */
public record AuthenticatedSubject(
        String subjectId,
        String subjectType,
        String ownerId,
        String credentialId,
        long statusVersion,
        String sessionGeneration) {
    public AuthenticatedSubject(
            String subjectId, String subjectType, String ownerId, String credentialId, long statusVersion) {
        this(subjectId, subjectType, ownerId, credentialId, statusVersion, null);
    }
}
