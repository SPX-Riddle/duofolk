package com.duofolk.chat.delivery;

import com.duofolk.chat.attachment.AttachmentService;
import com.duofolk.chat.connection.ConnectionContext;
import com.duofolk.chat.connection.RedisConnectionRoutes;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.chat.messaging.ContextResets;
import com.duofolk.chat.messaging.dto.CreateGroupRequest;
import com.duofolk.chat.messaging.dto.MessageContent;
import com.duofolk.chat.messaging.dto.SendMessageRequest;
import com.duofolk.chat.user.TicketAuthorization;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.UtcTimestamp;
import com.duofolk.common.test.AccessCounter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.duofolk.chat.messaging.ChatValues.digest;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What an Agent's turn frames send (09 section 8.2), from the frame check on the Agent's connection to the push
 * the trigger's sender receives.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TurnAccessIT {
    static final int ACK_BUDGET = 3;
    /** 09 section 8.2, a turn's result to the trigger's sender seeing the reply. */
    static final int RESULT_BUDGET = 12;
    /** 09 section 8.2, a connector's connection up to its welcome. */
    static final int CONNECT_BUDGET = 13;
    /**
     * What the user service does for it, as AgentAccessIT counts it: the request's authentication, the ticket's
     * rate limit and write, and the ticket's consumption with its recheck.
     */
    static final int CONNECT_USER_SIDE = 5;

    TurnFixture fixture;
    TurnRounds rounds;

    @BeforeAll
    void start() {
        fixture = new TurnFixture();
        rounds = TurnRounds.on(fixture.connection);
    }

    @BeforeEach
    void reset() {
        fixture.reset();
    }

    @AfterAll
    void stop() {
        if (fixture != null) {
            fixture.close();
        }
    }

    Map<String, Object> ref(long conversation, long turn) {
        return map("turnType", "chat", "conversationId", Long.toString(conversation), "turnId", Long.toString(turn));
    }

    /** ack to the sender seeing "processing": the frame check, one conditional update and the push. */
    @Test
    void anAckReachesTheSenderInThreeRoundTrips() throws Exception {
        long c = fixture.direct();
        long t = fixture.trigger(c, false);
        fixture.deliver(c);
        var counts = fixture.counter.during(() -> fixture.frame("ack", ref(c, t)));
        fixture.report("ack", 1, counts);
        var processing = fixture.pushed(1, "turnUpdated");
        var turn = (Map<?, ?>) processing.getLast().get("turn");
        assertEquals("processing", turn.get("state"));
        assertEquals(Long.toString(t), turn.get("turnId"));
        assertEquals(
                "processing",
                fixture.jdbc.queryForObject(
                        "SELECT state FROM agent_turn WHERE conversation_id=? AND turn_id=?", String.class, c, t));
        assertEquals(0, counts.http(), counts.toString());
        assertTrue(counts.mysql() + counts.valkey() <= ACK_BUDGET, counts.toString());
    }

    /** A turn stopped after it was sent keeps its stop; the late ack only records that the connector got it. */
    @Test
    void anAckAfterAStopIsDecidedFromTheRowAndKeepsTheStop() {
        long c = fixture.direct();
        long t = fixture.trigger(c, false);
        fixture.deliver(c);
        fixture.bridge.cancel(TurnFixture.FIRST, ref(c, t));
        fixture.frame("ack", ref(c, t));
        var row = fixture.jdbc.queryForMap(
                "SELECT state, received_at FROM agent_turn WHERE conversation_id=? AND turn_id=?", c, t);
        assertEquals("cancelled", row.get("state"));
        assertTrue(row.get("received_at") != null);
        var last = (Map<?, ?>) fixture.pushed(1, "turnUpdated").getLast().get("turn");
        assertEquals("cancelled", last.get("state"));
    }

    /**
     * The chat side of a connector's connection, from its hello to its welcome and readiness: the hello, the route
     * the connection registers before the welcome, and the readiness after it. The user side (the request's
     * authentication, the ticket and its consumption) is counted by {@code AgentAccessIT}. The budget counts Valkey
     * round trips: the route and its entry in the replica's route list are two commands sent together.
     */
    @Test
    void aConnectorsHelloReachesItsWelcome() throws Exception {
        var hello =
                fixture.db.json.readTree(Files.readString(Path.of("src/test/resources/fixtures/agent/v1/hello.json")));
        try (var routes = new RedisConnectionRoutes(fixture.redis, fixture.connection.factory())) {
            routes.start("replica", body -> {});
            fixture.push.routes = routes;
            // A first connection loads the scripts and creates the Agent's rows.
            var first = TurnFixture.context(TurnFixture.AGENT, "first");
            fixture.events.connected(first, hello);
            routes.register(first);
            fixture.events.ready(first);
            var next = TurnFixture.context(TurnFixture.AGENT, "next");
            long helloStart = rounds.count();
            var welcome = fixture.counter.during(() -> fixture.events.connected(next, hello));
            long routeStart = rounds.count();
            var registered = fixture.counter.during(() -> routes.register(next));
            long routeEnd = rounds.count();
            var ready = fixture.counter.during(() -> fixture.events.ready(next));
            fixture.report("connector hello", 1, welcome);
            fixture.report("connector route", 1, registered);
            fixture.report("connector ready", 1, ready);
            long chat = welcome.mysql() + (routeEnd - helloStart);
            System.out.printf(
                    "ACCESS connector hello and route Valkey round trips 1: %d + %d%n",
                    routeStart - helloStart, routeEnd - routeStart);
            assertEquals(0, welcome.http() + registered.http(), welcome + " " + registered);
            assertTrue(chat <= CONNECT_BUDGET - CONNECT_USER_SIDE, welcome + " " + registered);
        }
    }

    /** The Agent's reply to a turn, as the connector reports it. */
    Map<String, Object> replied(long conversation, long turn, String text) {
        var result = ref(conversation, turn);
        result.put("outcome", "replied");
        result.put("reply", map("format", "markdown", "text", text, "attachmentIds", List.of()));
        result.put("finishedAt", UtcTimestamp.format(Instant.now()));
        return result;
    }

    long questions() {
        return fixture.jdbc.queryForObject("SHOW GLOBAL STATUS LIKE 'Questions'", (rs, i) -> rs.getLong(2));
    }

    /**
     * A sent and acknowledged turn's result: everything it sends, and the serial round trips up to the reply
     * reaching the trigger's sender (MySQL statements, Valkey round trips and HTTP calls). What runs after that push
     * (the reply's own turns, its search task, the conversation's last number) is in the first count only.
     */
    long result(long conversation, boolean mention, int size) throws Exception {
        // A first turn creates the Agent's context and loads the scripts; the second is measured.
        long warm = fixture.trigger(conversation, mention);
        fixture.deliver(conversation);
        fixture.frame("ack", ref(conversation, warm));
        fixture.frame("turnResult", replied(conversation, warm, "warm"));
        long turn = fixture.trigger(conversation, mention);
        fixture.deliver(conversation);
        fixture.frame("ack", ref(conversation, turn));
        var reached = new long[2];
        fixture.push.received = frame -> {
            var data = (Map<?, ?>) frame.get("data");
            if (reached[0] == 0 && data != null && "messageCreated".equals(data.get("kind"))) {
                reached[0] = questions();
                reached[1] = rounds.count();
            }
        };
        var start = new long[2];
        var counts = fixture.counter.during(() -> {
            start[0] = questions();
            start[1] = rounds.count();
            fixture.frame("turnResult", replied(conversation, turn, "the reply"));
        });
        fixture.push.received = frame -> {};
        fixture.report("turnResult (all)", size, counts);
        // Each mark is one statement of its own, which the window leaves out.
        long mysql = reached[0] - start[0] - 1;
        long valkey = reached[1] - start[1];
        System.out.printf(
                "ACCESS turnResult to the sender's push %d: MySQL %d, Valkey round trips %d, HTTP %d%n",
                size, mysql, valkey, counts.http());
        var reply = fixture.pushed(1, "messageCreated").getLast();
        assertEquals("the reply", ((Map<?, ?>) ((Map<?, ?>) reply.get("message")).get("content")).get("text"));
        assertEquals(
                "replied",
                fixture.jdbc.queryForObject(
                        "SELECT state FROM agent_turn WHERE conversation_id=? AND turn_id=?",
                        String.class,
                        conversation,
                        turn));
        return mysql + valkey + counts.http();
    }

    @Test
    void aTurnsReplyReachesTheSenderWithinItsBudgetInADirectConversationAndAGroupOfTen() throws Exception {
        long direct = result(fixture.direct(), false, 2);
        fixture.reset();
        long group = result(fixture.group(10), true, 10);
        assertEquals(direct, group);
        assertTrue(direct <= RESULT_BUDGET, "round trips " + direct);
    }

    /** The reply's attachments are checked with one statement, however many there are. */
    @Test
    void aReplyWithOneOrFiveAttachmentsSendsTheSameStatements() throws Exception {
        var one = attachmentResult(1);
        fixture.reset();
        var five = attachmentResult(5);
        assertEquals(one.mysql(), five.mysql(), one + " " + five);
        assertEquals(one.http(), five.http(), one + " " + five);
    }

    /** A sent and acknowledged turn's result with {@code size} attachments the Agent uploaded for it. */
    AccessCounter.Counts attachmentResult(int size) throws Exception {
        long conversation = fixture.direct();
        long warm = fixture.trigger(conversation, false);
        fixture.deliver(conversation);
        fixture.frame("ack", ref(conversation, warm));
        fixture.frame("turnResult", replied(conversation, warm, "warm"));
        long turn = fixture.trigger(conversation, false);
        fixture.deliver(conversation);
        fixture.frame("ack", ref(conversation, turn));
        var handles = new ArrayList<String>();
        for (int i = 0; i < size; i++) {
            handles.add(upload(conversation, turn, "file-" + i + ".txt"));
        }
        var result = replied(conversation, turn, "files");
        result.put("reply", map("format", "markdown", "text", "files", "attachmentIds", handles));
        var counts = fixture.counter.during(() -> fixture.frame("turnResult", result));
        fixture.report("turnResult with attachments", size, counts);
        assertEquals(
                size,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM attachment_upload WHERE bound_message_id IS NOT NULL", Integer.class));
        return counts;
    }

    String upload(long conversation, long turn, String name) throws Exception {
        var agent = new ChatActor(TurnFixture.AGENT, UserType.AGENT, 1L);
        byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
        var intent = fixture.attachments.create(
                agent,
                new AttachmentService.Request(
                        Long.toString(conversation),
                        UUID.randomUUID().toString(),
                        name,
                        "text/plain",
                        bytes.length,
                        digest(name)),
                "normal",
                turn,
                () -> fixture.bridge.validateUpload(conversation, TurnFixture.AGENT, turn, "normal"));
        String handle = intent.get("attachmentId").toString();
        String capability =
                URI.create(intent.get("uploadUrl").toString()).getQuery().substring("capability=".length());
        fixture.attachments.upload(
                conversation,
                id(handle),
                capability,
                "text/plain",
                AttachmentService.disposition(name),
                new ByteArrayInputStream(bytes));
        return handle;
    }

    /**
     * Sending a turn whose history holds {@code records} forwarded chat records, each of two entries: the prompt
     * reads every record's entries together.
     */
    AccessCounter.Counts sendWithRecords(int records) throws Exception {
        long group = fixture.group(3);
        for (int i = 0; i < records; i++) {
            long message = fixture.messages
                    .send(
                            TurnFixture.FIRST,
                            group,
                            new SendMessageRequest(
                                    UUID.randomUUID().toString(),
                                    Instant.now(),
                                    new MessageContent("markdown", "record " + i, List.of(), List.of())),
                            false)
                    .messageId();
            fixture.jdbc.update(
                    "UPDATE message SET content = JSON_SET(content, '$.record', JSON_OBJECT())"
                            + " WHERE conversation_id=? AND id=?",
                    group,
                    message);
            fixture.jdbc.update(
                    "INSERT INTO message_forward_entry(conversation_id, message_id, entry_index, snapshot) VALUES"
                            + " (?, ?, 0, JSON_OBJECT('senderName', 'Ann', 'text', ?)),"
                            + " (?, ?, 1, JSON_OBJECT('senderName', 'Bob', 'text', 'second entry'))",
                    group,
                    message,
                    "forwarded " + i,
                    group,
                    message);
        }
        fixture.trigger(group, true);
        var counts = fixture.counter.during(() -> fixture.deliver(group));
        fixture.report("send a turn with forwarded records in its history", records, counts);
        String prompt = fixture.db.json.writeValueAsString(fixture.push.frames.stream()
                .filter(frame -> "turn".equals(frame.get("type")))
                .toList()
                .getLast());
        for (int i = 0; i < records; i++) {
            assertTrue(prompt.contains("Ann: forwarded " + i), prompt);
        }
        return counts;
    }

    @Test
    void aTurnWithOneOrFiveForwardedRecordsInItsHistorySendsTheSameStatements() throws Exception {
        var one = sendWithRecords(1);
        fixture.reset();
        var five = sendWithRecords(5);
        assertEquals(one, five, one + " " + five);
    }

    /**
     * The owner asks for the runtimes of {@code agents} of their Agents, each with a status and a last online time:
     * MySQL statements, Valkey round trips and HTTP calls.
     */
    List<Long> runtimes(int agents) throws Exception {
        var runtimes = new AgentRuntimes(
                new RedisRuntimeStore(fixture.redis, fixture.db.json),
                fixture.accounts,
                fixture.push,
                fixture.mappers.lastOnline);
        var ids = new ArrayList<String>();
        for (long agent = 200; agent < 200 + agents; agent++) {
            fixture.accounts.add(agent, "agent", 1L);
            runtimes.update(
                    agent, map("runtimeId", "fake", "version", "1", "model", "m", "runMode", "full", "state", "ready"));
            fixture.mappers.lastOnline.touch(agent);
            ids.add(Long.toString(agent));
        }
        var result = new AtomicReference<List<Map<String, Object>>>();
        long start = rounds.count();
        var counts = fixture.counter.during(() -> result.set(runtimes.query(TurnFixture.FIRST, ids)));
        long valkey = rounds.count() - start;
        fixture.report("agent runtimes", agents, counts);
        System.out.printf("ACCESS agent runtimes Valkey round trips %d: %d%n", agents, valkey);
        assertEquals(agents, result.get().size());
        for (var item : result.get()) {
            assertEquals("ready", ((Map<?, ?>) item.get("runtimeStatus")).get("state"));
            assertTrue(item.get("lastOnlineAt") != null, item.toString());
        }
        return List.of(counts.mysql(), valkey, counts.http());
    }

    @Test
    void theRuntimesOfOneOrFiveAgentsCostTheSame() throws Exception {
        var one = runtimes(1);
        fixture.reset();
        var five = runtimes(5);
        assertEquals(one, five, one + " " + five);
    }

    /** A context reset in a group where the person owns one Agent and where they own five: the same statements. */
    @Test
    void aContextResetOfOneOrFiveAgentsSendsTheSameStatements() throws Exception {
        var one = contextReset(1);
        fixture.reset();
        var five = contextReset(5);
        assertEquals(one.mysql(), five.mysql(), one + " " + five);
        assertEquals(one.http(), five.http(), one + " " + five);
    }

    /**
     * A reset, and then a dissolution, of a group where a message mentioned each of {@code agents} Agents: the open
     * turns are stopped with one locking read and one update, however many there are. MySQL statements, Valkey
     * round trips and HTTP calls of each.
     */
    List<List<Long>> stops(int agents) throws Exception {
        var invited = new ArrayList<String>(List.of(Long.toString(TurnFixture.AGENT), "5"));
        var mentions = new ArrayList<String>(List.of(Long.toString(TurnFixture.AGENT)));
        for (long agent = 100; agent < 100 + agents - 1; agent++) {
            fixture.accounts.add(agent, "agent", 1L);
            fixture.accounts.friend(1, agent);
            invited.add(Long.toString(agent));
            mentions.add(Long.toString(agent));
        }
        long group = fixture.groups.create(
                TurnFixture.FIRST, new CreateGroupRequest(UUID.randomUUID().toString(), "Group", invited));
        Runnable mention = () -> fixture.messages.send(
                TurnFixture.FIRST,
                group,
                new SendMessageRequest(
                        UUID.randomUUID().toString(),
                        Instant.now(),
                        new MessageContent("markdown", "everyone", mentions, List.of())),
                false);
        var resets = new ContextResets(fixture.db, fixture.bridge, fixture.sequences);
        resets.reset(TurnFixture.FIRST, group, UUID.randomUUID().toString());
        mention.run();
        String open = "SELECT COUNT(*) FROM agent_turn WHERE conversation_id=? AND state IN ('queued','processing')";
        assertEquals(agents, fixture.jdbc.queryForObject(open, Integer.class, group));
        long start = rounds.count();
        var reset = fixture.counter.during(
                () -> resets.reset(TurnFixture.FIRST, group, UUID.randomUUID().toString()));
        long resetRounds = rounds.count() - start;
        fixture.report("contextReset stopping open turns", agents, reset);
        assertEquals(0, fixture.jdbc.queryForObject(open, Integer.class, group));
        mention.run();
        assertEquals(agents, fixture.jdbc.queryForObject(open, Integer.class, group));
        start = rounds.count();
        var dissolve = fixture.counter.during(() -> fixture.groups.dissolve(TurnFixture.FIRST, group));
        long dissolveRounds = rounds.count() - start;
        fixture.report("dissolve stopping open turns", agents, dissolve);
        System.out.printf(
                "ACCESS stopping open turns Valkey round trips %d: reset %d, dissolve %d%n",
                agents, resetRounds, dissolveRounds);
        assertEquals(0, fixture.jdbc.queryForObject(open, Integer.class, group));
        assertEquals(
                2 * agents,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM agent_turn WHERE conversation_id=? AND state='cancelled'",
                        Integer.class,
                        group));
        return List.of(
                List.of(reset.mysql(), resetRounds, reset.http()),
                List.of(dissolve.mysql(), dissolveRounds, dissolve.http()));
    }

    @Test
    void stoppingTheOpenTurnsOfOneOrFiveAgentsSendsTheSameStatements() throws Exception {
        var one = stops(1);
        fixture.reset();
        var five = stops(5);
        assertEquals(one, five, one + " " + five);
    }

    /** The second reset of a group with the first person, {@code agents} of their Agents and one other person. */
    AccessCounter.Counts contextReset(int agents) throws Exception {
        var invited = new ArrayList<String>(List.of(Long.toString(TurnFixture.AGENT), "5"));
        for (long agent = 100; agent < 100 + agents - 1; agent++) {
            fixture.accounts.add(agent, "agent", 1L);
            fixture.accounts.friend(1, agent);
            invited.add(Long.toString(agent));
        }
        long group = fixture.groups.create(
                TurnFixture.FIRST, new CreateGroupRequest(UUID.randomUUID().toString(), "Group", invited));
        var resets = new ContextResets(fixture.db, fixture.bridge, fixture.sequences);
        // The first reset creates the Agents' contexts.
        resets.reset(TurnFixture.FIRST, group, UUID.randomUUID().toString());
        var result = new AtomicReference<Map<String, Object>>();
        var counts = fixture.counter.during(() -> result.set(
                resets.reset(TurnFixture.FIRST, group, UUID.randomUUID().toString())));
        fixture.report("contextReset", agents, counts);
        assertEquals(agents, ((List<?>) result.get().get("contexts")).size());
        assertEquals(
                agents,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM agent_context WHERE conversation_id=? AND context_epoch=3",
                        Integer.class,
                        group));
        assertEquals(
                agents,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM agent_context_version WHERE conversation_id=? AND context_epoch=2 "
                                + "AND to_seq IS NOT NULL",
                        Integer.class,
                        group));
        return counts;
    }

    /** The trigger's sender stops a turn: the cancelTurn frame of their web connection, as it is handled. */
    @Test
    void aSenderStopsATurnWithoutALock() throws Exception {
        long c = fixture.direct();
        long t = fixture.trigger(c, false);
        fixture.deliver(c);
        var web = new ConnectionContext(
                "tab",
                "replica",
                new TicketAuthorization("1", UserType.HUMAN, null, "d1", 1, "g", ConnectionChannel.WEB),
                "process",
                Instant.now());
        var frame = fixture.db.json.readTree(
                fixture.db.json.writeValueAsString(map("type", "cancelTurn", "id", "r1", "data", ref(c, t))));
        var answer = new java.util.concurrent.atomic.AtomicReference<Map<String, Object>>();
        var counts = fixture.counter.during(() -> answer.set(fixture.events.frame(web, frame)));
        fixture.report("cancelTurn", 1, counts);
        var data = (Map<?, ?>) answer.get().get("data");
        assertEquals("cancelled", data.get("state"));
        assertEquals(
                "cancelled",
                fixture.jdbc.queryForObject(
                        "SELECT state FROM agent_turn WHERE conversation_id=? AND turn_id=?", String.class, c, t));
        assertEquals(0, counts.http(), counts.toString());
    }
}
