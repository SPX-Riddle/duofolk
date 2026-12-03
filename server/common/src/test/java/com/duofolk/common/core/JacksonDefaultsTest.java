package com.duofolk.common.core;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JacksonDefaultsTest {
    record Sample(String id, String createdAt) {}

    record Timed(Instant time, Outcome outcome, String optional) {}

    enum Outcome {
        NO_REPLY,
        REPLIED
    }

    @Test
    void encodesUtcSecondsAndCamelCaseEnumsWithoutOptionalNulls() {
        var mapper = JacksonDefaults.mapper();
        var instant = Instant.parse("2026-11-01T08:05:09.123Z");
        String json = mapper.writeValueAsString(new Timed(instant, Outcome.NO_REPLY, null));
        assertEquals("{\"time\":\"2026-11-01 08:05:09\",\"outcome\":\"noReply\"}", json);
        var roundTrip = mapper.readValue(json, Timed.class);
        assertEquals(instant.truncatedTo(ChronoUnit.SECONDS), roundTrip.time());
        assertEquals(Outcome.NO_REPLY, roundTrip.outcome());
    }

    @Test
    void rejectsNonProtocolTimestamps() {
        var mapper = JacksonDefaults.mapper();
        for (String value : new String[] {
            "2026-11-01T08:05:09Z", "2026-02-30 08:05:09", "2026-11-01 08:05:09.123", "2026-11-01 08:05:09 PM"
        }) {
            assertThrows(RuntimeException.class, () -> mapper.readValue("{\"time\":\"" + value + "\"}", Timed.class));
        }
        assertThrows(RuntimeException.class, () -> mapper.readValue("{\"time\":1}", Timed.class));
    }

    @Test
    void envelopeRetainsRequiredNullDataAndTypeHintsAreInert() {
        var mapper = JacksonDefaults.mapper();
        assertTrue(mapper.readTree(mapper.writeValueAsString(ApiResponse.success(null, "trace-1")))
                .has("data"));
        var timed = mapper.readValue("""
            {"time":"2026-11-01 08:05:09","@class":"java.lang.Runtime","@type":"java.lang.Runtime"}
            """, Timed.class);
        assertEquals(Instant.parse("2026-11-01T08:05:09Z"), timed.time());
    }

    @Test
    void ignoresUnknownFieldsAndKeepsDatesAsValues() throws Exception {
        var mapper = JacksonDefaults.mapper();
        var sample = mapper.readValue("""
            {"id":"901","createdAt":"2026-11-01T00:00:00Z","unknown":"ignored"}
            """, Sample.class);
        assertEquals("901", sample.id());
        assertEquals("2026-11-01T00:00:00Z", sample.createdAt());
    }
}
