package com.duofolk.user.agent;

import com.duofolk.common.core.ApiException;
import com.duofolk.user.agent.dto.ConnectorInfo;
import com.duofolk.user.agent.dto.OnboardRequest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentServiceTest {
    @Test
    void rejectsMalformedMetadataAndUnsupportedRuntimeBeforeConsumingACode() {
        var metadata = new ConnectorInfo("1.0", "darwin", "arm64");
        assertThrows(
                ApiException.class,
                () -> AgentService.validate(new OnboardRequest("dfc_test", null, "codex", metadata, null)));
        for (String runtime : new String[] {null, "", "CodeBuddy", "1codex", "-codex", "code_buddy", "a".repeat(33)}) {
            var rejected = assertThrows(
                    ApiException.class,
                    () -> AgentService.validate(new OnboardRequest("dfc_test", "install", runtime, metadata, null)));
            assertEquals("UNSUPPORTED_RUNTIME", rejected.error().name());
            assertEquals("Unsupported runtime", rejected.getMessage());
        }
    }

    @Test
    void acceptsAnyWellFormedRuntime() {
        var metadata = new ConnectorInfo("1.0", "darwin", "arm64");
        for (String runtime : new String[] {"codex", "codebuddy", "kiro-cli", "a", "a".repeat(32)}) {
            assertDoesNotThrow(
                    () -> AgentService.validate(new OnboardRequest("dfc_test", "install", runtime, metadata, null)));
        }
    }

    @Test
    void defaultNamePreservesUnicodeAndStaysWithinProfileLimit() {
        String name = AgentService.defaultName("😀".repeat(32), "openclaw");
        assertEquals(32, name.codePointCount(0, name.length()));
        assertTrue(name.endsWith("'s openclaw"));
    }

    @Test
    void defaultNameFallsBackToTheRuntimeWhenNoOwnerPrefixFits() {
        assertEquals("Alice's codebuddy", AgentService.defaultName("Alice", "codebuddy"));
        String runtime = "a".repeat(29);
        assertEquals(runtime, AgentService.defaultName("Alice", runtime));
        assertEquals("A的 " + runtime, AgentService.defaultName("Alice", runtime, "zh-CN"));
    }
}
