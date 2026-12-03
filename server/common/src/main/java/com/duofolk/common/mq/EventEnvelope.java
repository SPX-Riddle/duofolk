package com.duofolk.common.mq;

import java.time.Instant;

public record EventEnvelope<T>(
        String eventId,
        String type,
        int schemaVersion,
        String aggregateType,
        String aggregateId,
        String aggregateVersion,
        Instant occurredAt,
        T data) {}
