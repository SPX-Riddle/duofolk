package com.duofolk.common.observability;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObservabilityTest {
    @Test
    void contextRestoresPreviousValues() {
        assertNull(LogContext.traceId());
        try (LogContext ignored = LogContext.open("t-1", "901")) {
            assertEquals("t-1", LogContext.traceId());
            assertEquals("901", LogContext.uid());
        }
        assertNull(LogContext.traceId());
    }

    @Test
    void redactsTokensAndCodes() {
        assertEquals(
                "token [REDACTED_TOKEN] code [REDACTED_CODE]",
                SensitiveDataRedactor.redact("token dfa_secret code 123456"));
    }

    @Test
    void stackTracesAreLoggedAndRedacted() {
        var context = new LoggerContext();
        var converter = new RedactedThrowableConverter();
        converter.setContext(context);
        converter.start();
        var failure = new IllegalStateException("upload failed for dfa_secret");
        var event =
                new LoggingEvent(getClass().getName(), context.getLogger("test"), Level.WARN, "failed", failure, null);
        String stack = converter.convert(event);
        assertTrue(stack.contains("IllegalStateException: upload failed for [REDACTED_TOKEN]"));
        assertTrue(stack.contains("stackTracesAreLoggedAndRedacted"));
        assertFalse(stack.contains("dfa_secret"));
        assertEquals(
                "",
                converter.convert(new LoggingEvent(
                        getClass().getName(), context.getLogger("test"), Level.WARN, "ok", null, null)));
    }

    @Test
    void redactsUnprefixedSessionsInCookiesJsonAndStructuredFields() {
        String secret = "randomSessionWithoutAnyPrefix";
        for (String message : List.of(
                "Cookie: sid=" + secret + "; theme=dark",
                "Set-Cookie: sid=" + secret + "; HttpOnly",
                "{\"sessionId\":\"" + secret + "\"}",
                "Authorization: Bearer " + secret,
                "password='secret with spaces'",
                "newPassword='secret with spaces'",
                "oldPassword='secret with spaces'")) {
            String result = SensitiveDataRedactor.redact(message);
            assertFalse(result.contains(secret));
            assertFalse(result.contains("secret with spaces"));
            assertTrue(result.contains("[REDACTED_SECRET]"));
        }
        assertEquals("sessionCount=4", SensitiveDataRedactor.redact("sessionCount=4"));
    }

    @Test
    void validatesTraceparent() {
        assertDoesNotThrow(() -> new Traceparent("00-0123456789abcdef0123456789abcdef-0123456789abcdef-01"));
        assertThrows(IllegalArgumentException.class, () -> new Traceparent("bad"));
    }
}
