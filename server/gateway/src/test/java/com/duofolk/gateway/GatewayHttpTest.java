package com.duofolk.gateway;

import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.InternalSignature;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.web.CurrentIdentity;
import com.duofolk.common.web.IdentityHeaders;
import com.duofolk.common.web.IdentitySigner;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayHttpTest {
    private static final String SECRET = "gateway-test-internal-secret-0123456789";
    private final JsonMapper json = JacksonDefaults.mapper();

    @Test
    void realGatewayAuthenticatesAndRoutesAtRootAndNestedPrefix() throws Exception {
        for (String prefix : List.of("", "/nested/chat")) {
            exercise(prefix);
        }
    }

    @Test
    void ticketSocketUsesThePublicOriginAndPreservesPrefix() throws Exception {
        for (String prefix : List.of("", "/nested/chat")) {
            var path = new AtomicReference<String>();
            var upstream = reactor.netty.http.server.HttpServer.create()
                    .host("127.0.0.1")
                    .port(0)
                    .route(routes -> routes.get(prefix + "/ws/agent/v1", (request, response) -> {
                        path.set(request.uri());
                        return response.sendWebsocket((inbound, outbound) ->
                                outbound.sendString(inbound.receive().asString()));
                    }))
                    .bindNow();
            try (var app = SpringApplication.run(
                            GatewayApplication.class,
                            "--server.port=0",
                            "--spring.main.web-application-type=reactive",
                            "--spring.webflux.base-path=" + prefix,
                            "--duofolk.base-path=" + prefix,
                            "--duofolk.internal-secret=" + SECRET,
                            "--duofolk.gateway.user-url=http://127.0.0.1:1",
                            "--duofolk.gateway.chat-ws-host=127.0.0.1",
                            "--duofolk.gateway.chat-url=http://127.0.0.1:1",
                            "--duofolk.gateway.public-base-url=https://example.org" + prefix,
                            "--CHAT_WS_HOST=127.0.0.1",
                            "--CHAT_WS_PORT=" + upstream.port());
                    var client = HttpClient.newHttpClient()) {
                var received = new CompletableFuture<String>();
                String address = "ws://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port") + prefix
                        + "/ws/agent/v1?ticket=test-ticket";
                var socket = client.newWebSocketBuilder()
                        .buildAsync(URI.create(address), new WebSocket.Listener() {
                            @Override
                            public void onOpen(WebSocket socket) {
                                socket.request(1);
                            }

                            @Override
                            public CompletionStage<?> onText(WebSocket socket, CharSequence text, boolean last) {
                                received.complete(text.toString());
                                return null;
                            }

                            @Override
                            public void onError(WebSocket socket, Throwable error) {
                                received.completeExceptionally(error);
                            }
                        })
                        .get(10, TimeUnit.SECONDS);
                socket.sendText("connector-probe", true).join();
                assertEquals("connector-probe", received.get(10, TimeUnit.SECONDS));
                assertEquals(prefix + "/ws/agent/v1?ticket=test-ticket", path.get());
                socket.abort();
            } finally {
                upstream.disposeNow();
            }
        }
    }

    private void exercise(String prefix) throws Exception {
        var authCalls = new AtomicInteger();
        var routed = new AtomicInteger();
        var unavailable = new AtomicBoolean();
        var rejected = new AtomicBoolean();
        var upstreamHeaders = new AtomicReference<Headers>();
        var authSignatureValid = new AtomicBoolean();
        HttpServer upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", exchange -> {
            byte[] body;
            int status = 200;
            if (exchange.getRequestURI().getPath().equals(prefix + "/internal/v1/auth/authenticate")) {
                authCalls.incrementAndGet();
                var headers = exchange.getRequestHeaders();
                authSignatureValid.set(InternalSignature.verify(
                        headers.getFirst("X-Internal-Caller"),
                        Long.parseLong(headers.getFirst("X-Internal-Expires")),
                        headers.getFirst("X-Internal-Signature"),
                        SECRET,
                        null,
                        Clock.systemUTC()));
                var request = json.readValue(exchange.getRequestBody(), AuthenticationRequest.class);
                if (unavailable.get()) {
                    status = 503;
                    body = json.writeValueAsBytes(
                            ApiResponse.failure(ErrorCode.AUTH_SERVICE_UNAVAILABLE, "unavailable", null, null));
                } else if (rejected.get()) {
                    status = 401;
                    body = json.writeValueAsBytes(
                            ApiResponse.failure(ErrorCode.CREDENTIAL_INVALID, "invalid", null, null));
                } else {
                    boolean agent = "agentToken".equals(request.kind()) || "agentUninstall".equals(request.kind());
                    boolean admin = "adminSession".equals(request.kind());
                    body = json.writeValueAsBytes(ApiResponse.success(
                            new AuthenticatedSubject(
                                    agent ? "42" : "21",
                                    admin ? "admin" : agent ? "agent" : "human",
                                    agent ? "21" : null,
                                    "a".repeat(64),
                                    1,
                                    agent || admin ? null : "active:1:test-generation"),
                            null));
                }
            } else {
                routed.incrementAndGet();
                upstreamHeaders.set(exchange.getRequestHeaders());
                body = json.writeValueAsBytes(Map.of(
                        "path",
                        exchange.getRequestURI().getPath(),
                        "query",
                        Objects.toString(exchange.getRequestURI().getQuery(), "")));
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        upstream.start();
        String upstreamUrl = "http://127.0.0.1:" + upstream.getAddress().getPort();
        try (var app = SpringApplication.run(
                GatewayApplication.class,
                "--server.port=0",
                "--spring.main.web-application-type=reactive",
                "--spring.webflux.base-path=" + prefix,
                "--duofolk.base-path=" + prefix,
                "--duofolk.internal-secret=" + SECRET,
                "--duofolk.gateway.user-url=" + upstreamUrl,
                "--duofolk.gateway.chat-ws-host=127.0.0.1",
                "--duofolk.gateway.chat-url=" + upstreamUrl,
                "--duofolk.gateway.admin-url=" + upstreamUrl,
                "--duofolk.gateway.public-base-url=https://example.org" + prefix)) {
            String url = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port") + prefix;
            try (var client = HttpClient.newHttpClient()) {
                assertEquals(
                        404,
                        send(client, url + "/internal/v1/auth/authenticate", "POST")
                                .statusCode());
                assertCode(
                        send(client, url + "/api/admin/v1/me", "GET", "Cookie", "sid=human"),
                        401,
                        ErrorCode.AUTH_REQUIRED.code());
                assertCode(
                        send(client, url + "/api/v1/me", "GET", "Cookie", "asid=administrator"),
                        401,
                        ErrorCode.AUTH_REQUIRED.code());
                assertCode(
                        send(client, url + "/api/admin/v1/me", "GET", "Authorization", "Bearer dfa_test"),
                        200,
                        ProtocolError.CREDENTIAL_NOT_ALLOWED.code);
                assertCode(
                        send(
                                client,
                                url + "/api/admin/v1/admins",
                                "POST",
                                "Cookie",
                                "asid=administrator",
                                "Origin",
                                "https://evil.example"),
                        200,
                        ErrorCode.FORBIDDEN.code());
                assertEquals(
                        200,
                        send(client, url + "/api/admin/v1/me", "GET", "Cookie", "sid=human; asid=administrator")
                                .statusCode());
                var adminIdentity = IdentitySigner.verify(
                        upstreamHeaders.get().getFirst(IdentityHeaders.IDENTITY),
                        upstreamHeaders.get().getFirst(IdentityHeaders.SIGNATURE),
                        SECRET,
                        null,
                        Clock.systemUTC());
                assertEquals(CurrentIdentity.SubjectType.ADMIN, adminIdentity.subjectType());
                assertEquals(CurrentIdentity.CredentialKind.ADMIN_SESSION, adminIdentity.credentialKind());
                authCalls.set(0);
                routed.set(0);
                assertEquals(404, send(client, url + "/api/v1/me-evil", "GET").statusCode());
                assertCode(send(client, url + "/api/v1/me", "GET"), 401, ErrorCode.AUTH_REQUIRED.code());
                assertCode(
                        send(
                                client,
                                url + "/api/v1/agents/onboarding-codes",
                                "POST",
                                "Authorization",
                                "Bearer dfa_test"),
                        200,
                        ProtocolError.CREDENTIAL_NOT_ALLOWED.code);
                assertCode(
                        send(
                                client,
                                url + "/api/v1/me",
                                "POST",
                                "Cookie",
                                "sid=test",
                                "Origin",
                                "https://evil.example"),
                        200,
                        ErrorCode.FORBIDDEN.code());
                assertCode(
                        send(
                                client,
                                url + "/api/v1/conversations/42/messages",
                                "POST",
                                "Cookie",
                                "sid=test",
                                "Origin",
                                "https://example.org"),
                        200,
                        ProtocolError.CREDENTIAL_NOT_ALLOWED.code);
                assertEquals(0, authCalls.get());
                assertEquals(0, routed.get());

                assertEquals(
                        200, send(client, url + "/api/v1/auth/login", "POST").statusCode());
                assertEquals(0, authCalls.get());
                String trace = "00-" + "1".repeat(32) + "-" + "2".repeat(16) + "-01";
                var response = send(
                        client,
                        url + "/api/v1/conversations/42/messages?q=hello",
                        "POST",
                        "Authorization",
                        "Bearer dfa_test",
                        "X-Auth-Identity",
                        "fake",
                        "X-Internal-Extra",
                        "fake",
                        "X-Forwarded-For",
                        "203.0.113.1",
                        "traceparent",
                        trace);
                assertEquals(200, response.statusCode(), response.body());
                assertEquals(
                        prefix + "/api/v1/conversations/42/messages",
                        json.readTree(response.body()).get("path").asText());
                assertEquals(
                        "q=hello", json.readTree(response.body()).get("query").asText());
                assertTrue(authSignatureValid.get());
                var headers = upstreamHeaders.get();
                var identity = IdentitySigner.verify(
                        headers.getFirst("X-Auth-Identity"),
                        headers.getFirst("X-Auth-Signature"),
                        SECRET,
                        null,
                        Clock.systemUTC());
                assertEquals("42", identity.subjectId());
                assertEquals(CurrentIdentity.CredentialKind.AGENT_TOKEN, identity.credentialKind());
                assertNull(headers.getFirst("X-Internal-Extra"));
                assertFalse(
                        Objects.toString(headers.getFirst("X-Forwarded-For")).contains("203.0.113.1"));
                assertEquals(
                        trace.substring(3, 35), headers.getFirst("traceparent").substring(3, 35));
                assertEquals(1, authCalls.get());

                assertEquals(
                        200,
                        send(client, url + "/api/v1/me", "GET", "Cookie", "sid=test")
                                .statusCode());
                assertEquals(2, authCalls.get());
                int delivered = routed.get();
                unavailable.set(true);
                response = send(client, url + "/api/v1/me", "GET", "Cookie", "sid=test");
                assertCode(response, 503, ErrorCode.AUTH_SERVICE_UNAVAILABLE.code());
                assertTrue(response.headers().allValues("Set-Cookie").isEmpty());
                assertEquals(delivered, routed.get());
                unavailable.set(false);
                rejected.set(true);
                assertCode(
                        send(client, url + "/api/v1/me", "GET", "Authorization", "Bearer dfa_test"),
                        401,
                        ErrorCode.CREDENTIAL_INVALID.code());
                assertEquals(delivered, routed.get());
                assertEquals(4, authCalls.get(), "Every business request must reauthenticate");
            }
        } finally {
            upstream.stop(0);
        }
    }

    @Test
    void originsCompareSchemeHostAndEffectivePortOnly() {
        URI expected = URI.create("https://example.org/nested/chat");
        assertTrue(GatewayAuthenticationFilter.sameOrigin("https://EXAMPLE.org:443", expected));
        for (String invalid : List.of(
                "null",
                "https://example.org/path",
                "http://example.org",
                "https://example.org:444",
                "https://user@example.org",
                "https://example.org?x=1")) {
            assertFalse(GatewayAuthenticationFilter.sameOrigin(invalid, expected), invalid);
        }
        assertFalse(GatewayAuthenticationFilter.sameOrigin(null, expected));
    }

    private HttpResponse<String> send(HttpClient client, String url, String method, String... headers)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (headers.length > 0) {
            request.headers(headers);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private void assertCode(HttpResponse<String> response, int status, int code) {
        assertEquals(status, response.statusCode(), response.body());
        assertEquals(code, json.readTree(response.body()).get("code").asInt(), response.body());
    }
}
