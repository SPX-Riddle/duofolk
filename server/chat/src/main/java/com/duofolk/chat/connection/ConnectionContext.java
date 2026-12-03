package com.duofolk.chat.connection;

import com.duofolk.chat.user.TicketAuthorization;

import java.time.Instant;

public record ConnectionContext(
        String id, String replica, TicketAuthorization authorization, String instanceId, Instant openedAt) {}
