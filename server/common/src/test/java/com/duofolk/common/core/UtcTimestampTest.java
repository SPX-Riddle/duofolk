package com.duofolk.common.core;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UtcTimestampTest {
    @Test
    void roundTripsUtcSeconds() {
        assertEquals("2026-10-30 08:05:09", UtcTimestamp.format(Instant.parse("2026-10-30T08:05:09Z")));
        assertEquals(Instant.parse("2026-10-30T08:05:09Z"), UtcTimestamp.parse("2026-10-30 08:05:09"));
    }

    @Test
    void rejectsInvalidCalendarAndRfc3339() {
        assertThrows(IllegalArgumentException.class, () -> UtcTimestamp.parse("2026-02-29 08:05:09"));
        assertThrows(IllegalArgumentException.class, () -> UtcTimestamp.parse("2026-10-30T08:05:09Z"));
    }
}
