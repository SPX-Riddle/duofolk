package com.duofolk.common.mq;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReliableMessagingTest {
    @Test
    void envelopeSeparatesSchemaAndAggregateVersion() {
        var e = new EventEnvelope<>("ev-1", "FriendAdded", 1, "friendship", "901:1842", "3", Instant.EPOCH, Map.of());
        assertEquals(1, e.schemaVersion());
        assertEquals("3", e.aggregateVersion());
    }
}
