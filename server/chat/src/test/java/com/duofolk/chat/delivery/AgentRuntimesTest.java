package com.duofolk.chat.delivery;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class AgentRuntimesTest {
    @Test
    void runtimeIdIsTranslatedOnlyAtTheExistingHttpBoundary() {
        var wireStatus = Map.<String, Object>of("runtimeId", "fake", "state", "ready");
        var http = AgentRuntimes.httpStatus(wireStatus);
        assertEquals("fake", http.get("kind"));
        assertFalse(http.containsKey("runtimeId"));

        var cachedLegacyStatus = Map.<String, Object>of("kind", "old-runtime", "state", "ready");
        assertEquals(cachedLegacyStatus, AgentRuntimes.httpStatus(cachedLegacyStatus));
    }
}
