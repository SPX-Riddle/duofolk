package com.duofolk.admin;

/** Credential ID is an opaque digest, never a reusable credential. */
public record AuthenticatedSubject(
        String subjectId, String subjectType, String ownerId, String credentialId, long statusVersion) {}
