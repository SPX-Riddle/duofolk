package com.duofolk.common.core;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProtocolExamplesTest {
    @Test
    void responseAndLastPageRoundTripTheActualProtocolExamples() throws Exception {
        var mapper = JacksonDefaults.mapper();
        var examples = Path.of("src/test/resources/fixtures/common");
        for (var item : Map.of("response.json", ApiResponse.class, "page.json", Page.class)
                .entrySet()) {
            String json = Files.readString(examples.resolve(item.getKey()));
            assertEquals(
                    mapper.readTree(json),
                    mapper.readTree(mapper.writeValueAsString(mapper.readValue(json, item.getValue()))));
        }
    }

    @Test
    void jvmDisplayRegionCannotChangeProtocolUtcValues() {
        TimeZone original = TimeZone.getDefault();
        try {
            Instant value = Instant.parse("2026-11-01T08:05:09Z");
            for (String region : List.of("Pacific/Honolulu", "Asia/Shanghai", "Europe/Berlin")) {
                TimeZone.setDefault(TimeZone.getTimeZone(region));
                assertEquals("\"2026-11-01 08:05:09\"", JacksonDefaults.mapper().writeValueAsString(value));
                assertEquals(value, JacksonDefaults.mapper().readValue("\"2026-11-01 08:05:09\"", Instant.class));
            }
        } finally {
            TimeZone.setDefault(original);
        }
    }
}
