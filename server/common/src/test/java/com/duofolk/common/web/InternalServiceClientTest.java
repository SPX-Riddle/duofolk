package com.duofolk.common.web;

import com.duofolk.common.test.TestHttp;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class InternalServiceClientTest {
    enum State {
        ALREADY_FINISHED
    }

    record Payload(Instant occurredAt, State state, String optional) {}

    @Test
    void realTransportUsesSharedUtcAndEnumPolicyInBothDirections() throws Exception {
        var received = new AtomicReference<String>();
        var upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/payload", exchange -> {
            received.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = """
                {"occurredAt":"2026-11-02 01:02:03","state":"alreadyFinished","futureField":true}
                """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        upstream.start();
        try {
            var client = new InternalServiceClient(
                    URI.create("http://127.0.0.1:" + upstream.getAddress().getPort()),
                    "test",
                    "test-secret-012345678901234567890123",
                    Clock.systemUTC(),
                    TestHttp.TIMEOUTS);
            var expected = new Payload(Instant.parse("2026-11-02T01:02:03Z"), State.ALREADY_FINISHED, null);
            assertEquals(expected, client.post("/payload", expected, Payload.class));
            assertEquals("{\"occurredAt\":\"2026-11-02 01:02:03\",\"state\":\"alreadyFinished\"}", received.get());
            assertEquals(expected, client.get("/payload", Payload.class));
            var query = new AtomicReference<String>();
            upstream.createContext("/query", exchange -> {
                query.set(URLDecoder.decode(exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8));
                byte[] response = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
                exchange.close();
            });
            assertTrue(client.get(
                            "/query?q={q}&cursor={cursor}",
                            Map.of("q", "人+test@example.org", "cursor", "a+b/="),
                            JsonNode.class)
                    .path("ok")
                    .asBoolean());
            assertEquals("q=人+test@example.org&cursor=a+b/=", query.get());
        } finally {
            upstream.stop(0);
        }
    }

    @Test
    void failedReadsRetryOnceButWritesNeverRetry() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new InternalServiceClient(builder.build());
        server.expect(requestTo("/read")).andRespond(withException(new IOException("timeout")));
        server.expect(requestTo("/read")).andRespond(withSuccess("ok", MediaType.TEXT_PLAIN));
        assertEquals("ok", client.get("/read", String.class));
        server.verify();
        server.reset();
        server.expect(requestTo("/write")).andRespond(withException(new IOException("timeout")));
        assertThrows(ResourceAccessException.class, () -> client.post("/write", "body", String.class));
        server.verify();
    }
}
