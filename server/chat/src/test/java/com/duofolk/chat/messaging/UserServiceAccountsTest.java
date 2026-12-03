package com.duofolk.chat.messaging;

import com.duofolk.chat.user.UserServiceClient;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.test.TestHttp;
import com.duofolk.common.web.InternalServiceClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UserServiceAccountsTest {
    /** Every user has friends 1..n where n is the user ID; the fake answers pages of at most 3 friends. */
    @Test
    void friendListsAreOneRequestPerHundredUsersAndOneMorePerExtraPage() throws Exception {
        var requests = new CopyOnWriteArrayList<List<?>>();
        var json = JacksonDefaults.mapper();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/v1/friends/lists", exchange -> {
            var users = (List<?>)
                    json.readValue(exchange.getRequestBody(), Map.class).get("users");
            requests.add(users);
            var data = new ArrayList<Map<String, Object>>();
            for (var entry : users) {
                var cursor = (Map<?, ?>) entry;
                long user = Long.parseLong((String) cursor.get("userId"));
                long after = Long.parseLong((String) cursor.get("after"));
                var ids = LongStream.rangeClosed(after + 1, Math.min(user, after + 3))
                        .mapToObj(Long::toString)
                        .toList();
                var item = new HashMap<String, Object>();
                item.put("userId", Long.toString(user));
                item.put("friendIds", ids);
                item.put("next", after + 3 < user ? ids.getLast() : null);
                data.add(item);
            }
            byte[] body = json.writeValueAsString(Map.of("code", 200, "message", "ok", "data", data))
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            var accounts = new UserServiceAccounts(new UserServiceClient(new InternalServiceClient(
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    "chat",
                    "test-internal-secret-0123456789012345",
                    Clock.systemUTC(),
                    TestHttp.TIMEOUTS)));
            var friends = accounts.friendIds(List.of(1L, 2L, 3L));
            assertEquals(1, requests.size(), "three users with at most three friends each");
            assertEquals(List.of(1L, 2L, 3L), friends.get(3L));
            requests.clear();
            var many = LongStream.rangeClosed(1, 101).boxed().toList();
            friends = accounts.friendIds(many);
            assertEquals(101, friends.size());
            assertEquals(LongStream.rangeClosed(1, 101).boxed().toList(), friends.get(101L));
            assertEquals(100, requests.getFirst().size());
            assertEquals(1, requests.get(1).size());
            // Pages of 3: user 101 needs 34 pages; every later request asks only for the users not done.
            assertEquals(2 + 33, requests.size());
            assertEquals(98, requests.get(2).size(), "users 4..101 have friends left after the first page");
        } finally {
            server.stop(0);
        }
    }
}
