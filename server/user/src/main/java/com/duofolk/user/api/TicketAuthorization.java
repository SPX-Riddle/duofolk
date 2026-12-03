package com.duofolk.user.api;

/** Bound connection identity; credentialId is a digest and cannot authenticate by itself. */
public record TicketAuthorization(
        String subjectId,
        String subjectType,
        String ownerId,
        String credentialId,
        long statusVersion,
        String sessionGeneration,
        String channel) {}
