package com.duofolk.common.core.config;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PublicUrlBasePathTest {
    private static StandardEnvironment environment(Map<String, Object> values) {
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", values));
        return environment;
    }

    @Test
    void derivesTheBasePathFromThePublicUrl() {
        assertEquals("", PublicUrlBasePath.basePath("https://chat.example.org"));
        assertEquals("", PublicUrlBasePath.basePath("http://localhost:18880/"));
        assertEquals("/team/chat", PublicUrlBasePath.basePath("https://example.org/team/chat/"));
        for (String invalid : new String[] {
            "ftp://example.org",
            "https://user@example.org",
            "https://example.org/a b",
            "https://example.org/a?x=1",
            "https://example.org//a",
            ""
        }) {
            assertThrows(IllegalStateException.class, () -> PublicUrlBasePath.basePath(invalid), invalid);
        }
    }

    @Test
    void appliesOnlyWhenEnabledAndRejectsAConflictingBasePath() {
        var processor = new PublicUrlBasePath();
        var disabled = environment(Map.of("PUBLIC_BASE_URL", "https://example.org/team"));
        processor.postProcessEnvironment(disabled, null);
        assertNull(disabled.getProperty("BASE_PATH"));

        var enabled =
                environment(Map.of(PublicUrlBasePath.ENABLED, "true", "PUBLIC_BASE_URL", "https://example.org/team"));
        processor.postProcessEnvironment(enabled, null);
        assertEquals("/team", enabled.getProperty("BASE_PATH"));

        var conflicting = environment(Map.of(
                PublicUrlBasePath.ENABLED,
                "true",
                "PUBLIC_BASE_URL",
                "https://example.org/team",
                "BASE_PATH",
                "/other"));
        assertThrows(IllegalStateException.class, () -> processor.postProcessEnvironment(conflicting, null));
    }
}
