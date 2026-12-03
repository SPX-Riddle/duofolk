package com.duofolk.gateway;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.config.DeploymentProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayProxyTest {
    @Test
    void onlyVersionedClientSocketPathsAreForwarded() {
        assertTrue(GatewayConfiguration.socketPath("/ws/agent/v1"));
        assertTrue(GatewayConfiguration.socketPath("/ws/web/v1"));
        assertFalse(GatewayConfiguration.socketPath("/ws"));
        assertFalse(GatewayConfiguration.socketPath("/ws/internal/v1"));
        assertFalse(GatewayConfiguration.socketPath("/ws/agent/v1/extra"));
        assertFalse(GatewayConfiguration.socketPath("/internal/v1/auth"));
    }

    @Test
    void automaticReadsAndTicketsNeverRenewSessions() {
        assertFalse(GatewayAuthenticationFilter.activeRequest(
                MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/me")), "/api/v1/me"));
        assertTrue(GatewayAuthenticationFilter.activeRequest(
                MockServerWebExchange.from(
                        MockServerHttpRequest.get("/api/v1/me").header("X-Duofolk-Activity", "active")),
                "/api/v1/me"));
        assertFalse(GatewayAuthenticationFilter.activeRequest(
                MockServerWebExchange.from(
                        MockServerHttpRequest.post("/api/v1/ws-tickets").header("X-Duofolk-Activity", "active")),
                "/api/v1/ws-tickets"));
        assertTrue(GatewayAuthenticationFilter.activeRequest(
                MockServerWebExchange.from(MockServerHttpRequest.post("/api/v1/agents/onboarding-codes")),
                "/api/v1/agents/onboarding-codes"));
    }

    @Test
    void forwardedAddressesAreReadFromTheLastTrustedHop() {
        var properties = new GatewayProperties(
                URI.create("http://user.example"),
                URI.create("http://chat.example"),
                URI.create("https://example.org"),
                Set.of("127.0.0.1", "127.0.0.2"));
        var deployment = new DeploymentProperties("test-secret", null, null, null, null, null, "");
        var filter = new GatewayAuthenticationFilter(
                new GatewayRoutePolicy(), null, properties, deployment, JacksonDefaults.mapper());
        assertEquals("203.0.113.9", filter.clientIp(exchange("127.0.0.1", "198.51.100.8, 203.0.113.9, 127.0.0.2")));
        assertEquals("203.0.113.9", filter.clientIp(exchange("203.0.113.9", "198.51.100.8")));
        assertEquals("127.0.0.1", filter.clientIp(exchange("127.0.0.1", "198.51.100.8, invalid")));
        assertEquals("127.0.0.1", filter.clientIp(exchange("127.0.0.1", "")));
    }

    private MockServerWebExchange exchange(String peer, String forwarded) {
        return MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/me")
                .remoteAddress(new InetSocketAddress(peer, 1234))
                .header("X-Forwarded-For", forwarded));
    }
}
