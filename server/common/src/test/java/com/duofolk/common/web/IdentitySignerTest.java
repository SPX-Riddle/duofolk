package com.duofolk.common.web;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IdentitySignerTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-30T08:00:00Z"), ZoneOffset.UTC);

    @Test
    void signsAndVerifiesCurrentSecret() {
        CurrentIdentity original = new CurrentIdentity(
                "901",
                CurrentIdentity.SubjectType.HUMAN,
                null,
                CurrentIdentity.CredentialKind.HUMAN_SESSION,
                "sess-1",
                Instant.parse("2026-10-30T08:01:00Z"));
        String header = IdentitySigner.encode(original);
        String signature = IdentitySigner.sign(header, "current");
        assertEquals(original, IdentitySigner.verify(header, signature, "current", null, clock));
    }

    @Test
    void acceptsPreviousSecretDuringRotation() {
        CurrentIdentity original = new CurrentIdentity(
                "1842",
                CurrentIdentity.SubjectType.AGENT,
                "901",
                CurrentIdentity.CredentialKind.AGENT_TOKEN,
                "agent-1",
                Instant.parse("2026-10-30T08:01:00Z"));
        String header = IdentitySigner.encode(original);
        assertEquals(original, IdentitySigner.verify(header, IdentitySigner.sign(header, "old"), "new", "old", clock));
    }

    @Test
    void rejectsExpiredAndInvalidSignatures() {
        CurrentIdentity expired = new CurrentIdentity(
                "901",
                CurrentIdentity.SubjectType.HUMAN,
                null,
                CurrentIdentity.CredentialKind.HUMAN_SESSION,
                "sess-1",
                Instant.parse("2026-10-30T07:59:00Z"));
        String header = IdentitySigner.encode(expired);
        assertThrows(
                SecurityException.class,
                () -> IdentitySigner.verify(header, IdentitySigner.sign(header, "secret"), "secret", null, clock));
        assertThrows(SecurityException.class, () -> IdentitySigner.verify(header, "bad", "secret", null, clock));
    }

    @Test
    void rollingKeysRequirePreparationAndAllowThirtySecondsOfSkew() {
        var identity = new CurrentIdentity(
                "901",
                CurrentIdentity.SubjectType.HUMAN,
                null,
                CurrentIdentity.CredentialKind.HUMAN_SESSION,
                "session",
                clock.instant().minusSeconds(30));
        String encoded = IdentitySigner.encode(identity);
        String oldSignature = IdentitySigner.sign(encoded, "old");
        String newSignature = IdentitySigner.sign(encoded, "new");
        assertThrows(SecurityException.class, () -> IdentitySigner.verify(encoded, newSignature, "old", null, clock));
        for (String signature : List.of(oldSignature, newSignature)) {
            assertEquals(identity, IdentitySigner.verify(encoded, signature, "old", "new", clock));
            assertEquals(identity, IdentitySigner.verify(encoded, signature, "new", "old", clock));
        }
        assertEquals(identity, IdentitySigner.verify(encoded, newSignature, "new", null, clock));
        assertThrows(SecurityException.class, () -> IdentitySigner.verify(encoded, oldSignature, "new", null, clock));
        assertThrows(
                SecurityException.class,
                () -> IdentitySigner.verify(
                        encoded, newSignature, "new", null, Clock.offset(clock, Duration.ofSeconds(1))));
    }
}
