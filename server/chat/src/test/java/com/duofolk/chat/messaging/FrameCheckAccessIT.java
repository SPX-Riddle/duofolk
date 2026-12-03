package com.duofolk.chat.messaging;

import com.duofolk.chat.TestSettings;
import com.duofolk.chat.connection.ChatConnectionEvents;
import com.duofolk.chat.connection.ConnectionContext;
import com.duofolk.chat.connection.InvalidFrame;
import com.duofolk.chat.user.AccountRecords;
import com.duofolk.chat.user.TicketAuthorization;
import com.duofolk.chat.user.UserServiceClient;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.redis.AccountRecord;
import com.duofolk.common.test.TestHttp;
import com.duofolk.common.web.InternalServiceClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * What the check of each WebSocket frame sends (09 section 8.2): one read of the account record for a frame of an
 * Agent connection and for a web ping, with nothing from MySQL.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FrameCheckAccessIT {
    static final int FRAME_CHECK_BUDGET = 1;
    static final int PING_BUDGET = 1;

    ReadFixture fixture;
    ChatConnectionEvents events;
    final TicketAuthorization agent =
            new TicketAuthorization("3", UserType.AGENT, "1", "d2", 4, null, ConnectionChannel.AGENT);
    final TicketAuthorization web =
            new TicketAuthorization("1", UserType.HUMAN, null, "d1", 2, "active:2:g", ConnectionChannel.WEB);

    @BeforeAll
    void start() {
        fixture = new ReadFixture();
        fixture.reset();
        // Never called: every record below is complete, so no check asks the user service.
        var users = new UserServiceClient(new InternalServiceClient(
                URI.create("http://127.0.0.1:9"), "chat", "test", Clock.systemUTC(), TestHttp.TIMEOUTS));
        events = new ChatConnectionEvents(
                users,
                new AccountRecords(fixture.redis, users),
                fixture.db,
                null,
                null,
                fixture.notifications,
                null,
                TestSettings.chat(),
                TestSettings.deployment(),
                null,
                null,
                null,
                fixture.mappers.connections,
                fixture.mappers.lastOnline);
        var hash = fixture.redis.opsForHash();
        hash.put(AccountRecord.key("1"), AccountRecord.GUARD, "active:2:g");
        hash.put(
                AccountRecord.key("1"),
                AccountRecord.SESSION + "d1",
                "{\"userId\":\"1\",\"generation\":\"active:2:g\",\"authorizationVersion\":2,\"createdAt\":1,"
                        + "\"lastActiveAt\":1,\"expiresAt\":" + (System.currentTimeMillis() + 600_000) + "}");
        hash.put(AccountRecord.key("1"), "inboxSeq", "7");
        hash.put(
                AccountRecord.key("3"),
                AccountRecord.AGENT,
                "{\"a\":4,\"b\":1,\"data\":{\"id\":3,\"ownerId\":1,\"status\":\"active\",\"statusVersion\":4,"
                        + "\"ownerStatus\":\"active\",\"ownerStatusVersion\":1,\"digest\":\"d2\"}}");
        hash.put(AccountRecord.key("3"), AccountRecord.ROUTE + "current", "{}");
        // The connection row the Agent's hello wrote, for the check that read it.
        fixture.jdbc.update("INSERT INTO agent_connection(agent_id, connection_id, connector_instance_id, replica_id,"
                + " account_status_version, connected_at) VALUES (3, 'current', 'process', 'replica', 4,"
                + " UTC_TIMESTAMP(3))");
    }

    @AfterAll
    void stop() {
        if (fixture != null) {
            fixture.close();
        }
    }

    ConnectionContext connection(String id, TicketAuthorization auth) {
        return new ConnectionContext(id, "replica", auth, "process", Instant.now());
    }

    /** A ping as the connection answers it: the check, and the pong's data. */
    Map<String, Object> ping(ConnectionContext connection) {
        return events.ping(connection);
    }

    @Test
    void anAgentFrameIsCheckedWithOneRecordRead() throws Exception {
        var current = connection("current", agent);
        var checked = fixture.counter.during(() -> events.authorize(current));
        fixture.report("agent frame check", 1, checked);
        assertEquals(0, checked.mysql(), checked.toString());
        assertEquals(FRAME_CHECK_BUDGET, checked.valkey() + checked.http(), checked.toString());

        // A connection a newer one replaced has no route left in the record.
        var replaced = connection("replaced", agent);
        assertEquals(
                "CREDENTIAL_INVALID",
                assertThrows(ApiException.class, () -> events.authorize(replaced))
                        .error()
                        .name());
    }

    @Test
    void aWebPingIsCheckedAndAnsweredWithOneRecordRead() throws Exception {
        var tab = connection("tab", web);
        var counts = fixture.counter.during(() -> assertEquals(Map.of("inboxSeq", "7"), ping(tab)));
        fixture.report("web ping", 1, counts);
        assertEquals(0, counts.mysql(), counts.toString());
        assertEquals(PING_BUDGET, counts.valkey() + counts.http(), counts.toString());
    }

    /** 09 section 8.2, opening a page: the web hello reads the record once, with the welcome's event number. */
    @Test
    void aWebHelloIsCheckedWithOneRecordRead() throws Exception {
        var hello =
                fixture.db.json.readTree(Files.readString(Path.of("src/test/resources/fixtures/web/v1/hello.json")));
        var tab = connection("hello", web);
        var welcome = new AtomicReference<Map<String, Object>>();
        var counts = fixture.counter.during(() -> welcome.set(events.connected(tab, hello)));
        fixture.report("web hello", 1, counts);
        assertEquals("7", ((Map<?, ?>) welcome.get().get("data")).get("inboxSeq"));
        assertEquals(0, counts.mysql(), counts.toString());
        assertEquals(1, counts.valkey() + counts.http(), counts.toString());
    }

    /** Data that cannot be read is the client's error (closed with 4000); the work behind a frame never is. */
    @Test
    void onlyTheReadingOfAFrameRaisesAClientError() throws Exception {
        var tab = connection("tab", web);
        var json = fixture.db.json;
        assertThrows(
                InvalidFrame.class,
                () -> events.checkedFrame(
                        tab,
                        json.readTree("{\"type\":\"sendMessage\",\"id\":\"s\",\"data\":{\"conversationId\":\"1\","
                                + "\"clientRequestId\":\"r\",\"requestCreatedAt\":\"not a time\"}}")));
        assertThrows(
                InvalidFrame.class,
                () -> events.checkedFrame(
                        tab,
                        json.readTree("{\"type\":\"markRead\",\"id\":\"m\",\"data\":{\"conversationId\":\"1\","
                                + "\"seq\":\"not a number\"}}")));
        assertThrows(
                InvalidFrame.class,
                () -> events.checkedFrame(
                        tab, json.readTree("{\"type\":\"syncInbox\",\"id\":\"y\",\"data\":{\"afterSeq\":\"x\"}}")));
    }
}
