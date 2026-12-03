package com.duofolk.chat.events;

import com.duofolk.common.core.InternalSignature;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.test.TestHttp;
import com.duofolk.common.web.InternalServiceClient;
import com.duofolk.common.web.InternalServiceClients;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountEventReceiptClientTest {
    @Test
    void signsPrefixedReceiptsAndRetriesSameIdentityAfterUnavailableOrBusinessFailure() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var attempts = new AtomicInteger();
        var signed = new AtomicBoolean(true);
        var bodies = new CopyOnWriteArrayList<String>();
        String secret = "integration-receipt-secret";
        server.createContext("/nested/chat/internal/v1/user-events/receipts", exchange -> {
            var headers = exchange.getRequestHeaders();
            boolean valid = "chat".equals(headers.getFirst("X-Internal-Caller"))
                    && InternalSignature.verify(
                            "chat",
                            Long.parseLong(headers.getFirst("X-Internal-Expires")),
                            headers.getFirst("X-Internal-Signature"),
                            secret,
                            null,
                            Clock.systemUTC());
            if (!valid) {
                signed.set(false);
            }
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int attempt = attempts.incrementAndGet();
            byte[] response = (attempt == 2
                            ? "{\"code\":10003,\"message\":\"Rejected\",\"data\":null}"
                            : "{\"code\":200,\"message\":\"OK\",\"data\":null}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(attempt == 1 ? 503 : 200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            var url = InternalServiceClients.serviceBase(
                    "http://127.0.0.1:" + server.getAddress().getPort(), "/nested/chat");
            var client = new AccountEventReceiptClient(
                    new InternalServiceClient(url, "chat", secret, Clock.systemUTC(), TestHttp.TIMEOUTS));
            var receipt = new AccountEventReceiptClient.Receipt("task", "event", 7);
            assertThrows(RuntimeException.class, () -> client.send(receipt));
            assertEquals(1, attempts.get(), "Transport must not silently retry a write");
            assertThrows(IllegalStateException.class, () -> client.send(receipt));
            client.send(receipt);
            client.send(receipt);
            assertTrue(signed.get());
            assertEquals(4, bodies.size());
            for (String body : bodies) {
                assertEquals(
                        receipt, JacksonDefaults.mapper().readValue(body, AccountEventReceiptClient.Receipt.class));
            }
        } finally {
            server.stop(0);
        }
    }
}
