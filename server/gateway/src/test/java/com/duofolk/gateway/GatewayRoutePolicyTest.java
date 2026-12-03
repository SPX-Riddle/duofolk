package com.duofolk.gateway;

import com.duofolk.common.web.CurrentIdentity.CredentialKind;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayRoutePolicyTest {
    private final GatewayRoutePolicy policy = new GatewayRoutePolicy();

    @Test
    void internalAndLookalikePathsAreNeverForwarded() {
        for (String path : List.of(
                "/internal",
                "/internal/v1/friends/check",
                "/api/v1/agents-evil",
                "/api/v1/me/../auth/login",
                "/api/v1/me;extra",
                "/api/v1/%6de")) {
            assertTrue(policy.resolve(path, "POST").isEmpty(), path);
        }
    }

    @Test
    void browserSendPathIsNotAnHttpFallback() {
        var route = policy.resolve("/api/v1/conversations/42/messages", "POST").orElseThrow();
        assertFalse(route.credentials().contains(CredentialKind.HUMAN_SESSION));
        assertTrue(route.credentials().contains(CredentialKind.AGENT_TOKEN));
    }

    @Test
    void agentTokenCannotUseOwnerRoutesOrModifyHumanProfile() {
        for (String path : List.of(
                "/api/v1/agents",
                "/api/v1/agents/onboarding-codes",
                "/api/v1/agents/42/reconnect",
                "/api/v1/agents/42/friends",
                "/api/v1/me")) {
            assertFalse(policy.resolve(path, "POST").orElseThrow().credentials().contains(CredentialKind.AGENT_TOKEN));
        }
        assertTrue(
                policy.resolve("/api/v1/me", "GET").orElseThrow().credentials().contains(CredentialKind.AGENT_TOKEN));
        var mentions =
                policy.resolve("/api/v1/conversations/42/mentions", "GET").orElseThrow();
        assertEquals(Set.of(CredentialKind.HUMAN_SESSION), mentions.credentials());
    }

    @Test
    void publicExceptionsDoNotLeakIntoSiblingPathsOrMethods() {
        String file = "10233-" + "a".repeat(32);
        for (String format : List.of("png", "jpg", "webp")) {
            assertTrue(policy.resolve("/files/avatars/" + file + "." + format, "GET")
                    .orElseThrow()
                    .publicAccess());
        }
        assertTrue(policy.resolve("/files/avatars/" + file + ".gif", "GET").isEmpty());
        assertTrue(policy.resolve("/files/avatars/" + "a".repeat(64) + ".png", "GET")
                .isEmpty());
        assertTrue(
                policy.resolve("/api/v1/agents/onboard", "POST").orElseThrow().publicAccess());
        assertTrue(
                policy.resolve("/api/v1/auth/challenges", "POST").orElseThrow().publicAccess());
        assertFalse(
                policy.resolve("/api/v1/auth/challenges", "GET").orElseThrow().publicAccess());
        assertFalse(policy.resolve("/api/v1/agents/onboarding-codes", "POST")
                .orElseThrow()
                .publicAccess());
        assertFalse(policy.resolve("/api/v1/auth/logout", "POST").orElseThrow().publicAccess());
        assertFalse(policy.resolve("/api/v1/auth/login", "GET").orElseThrow().publicAccess());
    }

    @Test
    void administratorLoginIsTheOnlyPublicAdminRouteAndUsesItsOwnCredential() {
        assertTrue(
                policy.resolve("/api/admin/v1/auth/login", "POST").orElseThrow().publicAccess());
        for (String path : List.of("/api/admin/v1/auth/login", "/api/admin/v1/me", "/api/admin/v1/admins")) {
            var route = policy.resolve(path, "GET").orElseThrow();
            assertEquals("admin", route.service());
            assertFalse(route.publicAccess());
            assertEquals(Set.of(CredentialKind.ADMIN_SESSION), route.credentials());
        }
        assertTrue(policy.resolve("/api/admin/v1-evil/me", "GET").isEmpty());
    }
}
