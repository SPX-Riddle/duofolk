package com.duofolk.chat.user;

import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.chat.user.model.UserType;

/** Bound connection identity; credentialId is a digest and cannot authenticate by itself. */
public record TicketAuthorization(
        String subjectId,
        UserType subjectType,
        String ownerId,
        String credentialId,
        long statusVersion,
        String sessionGeneration,
        ConnectionChannel channel) {}
