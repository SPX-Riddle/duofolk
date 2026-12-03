package com.duofolk.chat.user;

import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.test.TestHttp;
import com.duofolk.common.web.InternalServiceClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UserServiceClientTest {
    private static final String PROFILES = "{\"code\":200,\"message\":\"ok\",\"data\":[{\"id\":\"42\","
            + "\"type\":\"human\",\"nickname\":\"Owner\",\"language\":\"en\"}]}";
    private static final String NOT_FRIENDS =
            "{\"code\":200,\"message\":\"ok\",\"data\":[{\"userId\":\"42\",\"friendId\":\"43\","
                    + "\"friends\":false,\"reason\":\"NOT_FRIENDS\"}]}";

    @Test
    void typedProfilesAndNegativeFriendshipDifferFromUnavailableOrMalformedReplies() throws Exception {
        var mode = new AtomicInteger();
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            int status = mode.get() == 1 ? 503 : mode.get() == 5 ? 401 : 200;
            String body = mode.get() == 5
                    ? "{\"code\":10001,\"data\":null}"
                    : mode.get() == 2
                            ? "{}"
                            : mode.get() == 3
                                    ? "invalid json"
                                    : mode.get() == 4
                                            ? "{\"code\":200,\"data\":{}}"
                                            : status == 503
                                                    ? "{\"code\":10002,\"message\":\"unavailable\",\"data\":null}"
                                                    : exchange.getRequestURI()
                                                                    .getPath()
                                                                    .contains("profiles")
                                                            ? PROFILES
                                                            : NOT_FRIENDS;
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            var client = new UserServiceClient(new InternalServiceClient(
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    "chat",
                    "test-internal-secret-0123456789012345",
                    Clock.systemUTC(),
                    TestHttp.TIMEOUTS));
            assertEquals("Owner", client.profiles(List.of("42")).getFirst().nickname());
            assertFalse(client.friends("42", "43").friends());
            for (int failure = 1; failure <= 4; failure++) {
                mode.set(failure);
                int before = calls.get();
                assertThrows(ApiException.class, () -> client.friends("42", "43"));
                assertEquals(before + 1, calls.get(), "POST must not retry after unknown outcomes");
            }
            mode.set(5);
            assertEquals(
                    ErrorCode.AUTH_REQUIRED,
                    assertThrows(
                                    ApiException.class,
                                    () -> client.recheck(new TicketAuthorization(
                                            "42",
                                            UserType.HUMAN,
                                            null,
                                            "digest",
                                            1,
                                            "generation",
                                            ConnectionChannel.WEB)))
                            .error());
        } finally {
            server.stop(0);
        }
    }
}
