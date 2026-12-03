package com.duofolk.chat.messaging;

import com.duofolk.chat.attachment.AttachmentService;
import com.duofolk.chat.connection.ChatConnectionEvents;
import com.duofolk.chat.connection.ConnectionContext;
import com.duofolk.chat.conversation.ValkeyConversationSequences;
import com.duofolk.chat.messaging.ValkeyRounds.Cost;
import com.duofolk.chat.messaging.dto.CreateGroupRequest;
import com.duofolk.chat.messaging.dto.ForwardSource;
import com.duofolk.chat.messaging.dto.MessageContent;
import com.duofolk.chat.messaging.dto.SendMessageRequest;
import com.duofolk.chat.messaging.model.ForwardMode;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.test.AccessCounter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.duofolk.chat.messaging.ReadFixture.FIRST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a send over the web channel costs until its receipt, and what its delivery costs until the receivers get it
 * (09 section 8.2), for a direct conversation and groups of 3 and 20 people. Valkey commands sent together count as
 * one round trip.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SendAccessIT {
    /** 09 section 8.2: the frame check and the sequence, then the conditional insert. */
    static final int SEND_BUDGET = 2;
    /** 09 section 8.2: the receivers, then their change streams. */
    static final int RECEIVE_BUDGET = 2;
    /**
     * Everything a message costs after its receipt: its change streams, then one round trip that marks it delivered,
     * moves the conversation up, marks the sender's read position and queues its search index task. The receivers
     * come with the insert.
     */
    static final int DELIVERY_BUDGET = 2;

    ReadFixture fixture;
    ValkeyRounds rounds;
    ChatConnectionEvents events;
    final ConnectionContext tab = ReadFixture.TAB;

    @BeforeAll
    void start() {
        fixture = new ReadFixture();
        rounds = ValkeyRounds.on(fixture.connection);
    }

    @AfterAll
    void stop() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @BeforeEach
    void reset() {
        fixture.reset();
        fixture.people(25);
        fixture.session();
        events = fixture.events();
    }

    long group(int people) {
        var others = new ArrayList<String>();
        others.add("2");
        others.add("5");
        for (long user = 7; others.size() < people - 1; user++) {
            others.add(Long.toString(user));
        }
        return fixture.groups.create(
                FIRST, new CreateGroupRequest(UUID.randomUUID().toString(), "g", others));
    }

    JsonNode frame(long conversation, String text) {
        return frame(conversation, new MessageContent("markdown", text, List.of(), List.of()));
    }

    JsonNode frame(long conversation, MessageContent content) {
        var request = new SendMessageRequest(
                UUID.randomUUID().toString(), Instant.now().truncatedTo(ChronoUnit.SECONDS), content);
        var data = (ObjectNode) fixture.db.json.valueToTree(request);
        data.put("conversationId", Long.toString(conversation));
        var frame = fixture.db.json.createObjectNode();
        frame.put("type", "sendMessage");
        frame.put("id", UUID.randomUUID().toString());
        frame.set("data", data);
        return frame;
    }

    /** The frame as the connection handles it once it is read: its check together with its work. */
    Map<String, Object> handle(JsonNode frame) {
        return events.checkedFrame(tab, frame);
    }

    Cost measure(AccessCounter.Action action) throws Exception {
        return rounds.measure(fixture.counter, action);
    }

    void report(String operation, int people, Cost cost) {
        cost.report(operation, people);
    }

    /**
     * Sends two messages and returns the costs of a send to its receipt, of its delivery until the receivers get it,
     * and of its whole delivery, with the writes after the push.
     */
    Cost[] sendAndDeliver(long conversation, String operation, int people) throws Exception {
        // A warm conversation: its counter exists, as for every send but the first after an idle week.
        handle(frame(conversation, "warm up"));
        fixture.runDeferred();
        var send = sendDeferred(conversation);
        fixture.push.stop = true;
        var receive = measure(this::runTheDelivery);
        fixture.push.stop = false;
        sendDeferred(conversation);
        var delivery = measure(this::runTheDelivery);
        report("send " + operation, people, send);
        report("receive " + operation, people, receive);
        report("delivery " + operation, people, delivery);
        return new Cost[] {send, receive, delivery};
    }

    /** Sends one message, leaving its delivery in the fixture, and returns the cost to the receipt. */
    Cost sendDeferred(long conversation) throws Exception {
        return sendDeferred(frame(conversation, "measured"));
    }

    Cost sendDeferred(JsonNode frame) throws Exception {
        fixture.defer = true;
        var reply = new AtomicReference<Map<String, Object>>();
        var send = measure(() -> reply.set(handle(frame)));
        assertEquals("messageAccepted", reply.get().get("type"), reply.get().toString());
        fixture.defer = false;
        // The send left only its delivery: nothing else follows the receipt.
        assertEquals(1, fixture.deferred.size());
        return send;
    }

    void runTheDelivery() {
        var left = List.copyOf(fixture.deferred);
        fixture.deferred.clear();
        left.forEach(Runnable::run);
    }

    @Test
    void aSendCostsTheSameInADirectConversationAndInGroupsOfThreeAndTwenty() throws Exception {
        var direct = sendAndDeliver(fixture.direct(), "direct", 2);
        var three = sendAndDeliver(group(3), "group", 3);
        var twenty = sendAndDeliver(group(20), "group", 20);

        for (var cost : List.of(direct, three, twenty)) {
            assertTrue(cost[0].roundTrips() <= SEND_BUDGET, cost[0].toString());
            assertTrue(cost[1].roundTrips() <= RECEIVE_BUDGET, cost[1].toString());
            assertTrue(cost[2].roundTrips() <= DELIVERY_BUDGET, cost[2].toString());
        }
        assertEquals(three[0], twenty[0], "a send does not grow with the group");
        assertEquals(three[1].roundTrips(), twenty[1].roundTrips(), "a delivery does not grow with the group");
        assertEquals(three[2].roundTrips(), twenty[2].roundTrips(), "nor does all of it");
        assertEquals(three[2].counts().mysql(), twenty[2].counts().mysql(), "nor do its statements");
    }

    /** Messages of the first person in the conversation, delivered, to quote or forward. */
    List<String> sources(long conversation, int count) {
        var sources = new ArrayList<String>();
        for (int i = 0; i < count; i++) {
            sources.add(Long.toString(fixture.send(conversation, FIRST, "source " + i)));
        }
        return sources;
    }

    MessageContent quoting(List<String> sources) {
        return new MessageContent("markdown", "quoting", List.of(), List.of(), null, null, sources);
    }

    /** The costs to the receipt of a send quoting one source and of one quoting five, after a warm-up. */
    Cost[] quotingSends(long conversation, String kind) throws Exception {
        var sources = sources(conversation, 5);
        sendDeferred(frame(conversation, quoting(sources)));
        fixture.runDeferred();
        var one = sendDeferred(frame(conversation, quoting(sources.subList(0, 1))));
        fixture.runDeferred();
        var five = sendDeferred(frame(conversation, quoting(sources)));
        fixture.runDeferred();
        report("send quoting " + kind, 1, one);
        report("send quoting " + kind, 5, five);
        assertEquals(
                5L,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM message_quote WHERE conversation_id = ?"
                                + " AND message_id = (SELECT MAX(id) FROM message WHERE conversation_id = ?)",
                        Long.class,
                        conversation,
                        conversation));
        return new Cost[] {one, five};
    }

    /** A send that quotes one source or five (the protocol's limit) costs what a plain send costs, in each kind. */
    @Test
    void aQuotingSendCostsWhatAPlainSendCostsWithOneOrFiveSources() throws Exception {
        var direct = quotingSends(fixture.direct(), "direct");
        var group = quotingSends(group(3), "group");
        for (var costs : List.of(direct, group)) {
            assertTrue(costs[0].roundTrips() <= SEND_BUDGET, costs[0].toString());
            assertEquals(costs[0], costs[1], "five sources cost what one does");
        }
    }

    /** The transactions open on the server, every pooled connection included; reading them needs root. */
    long openTransactions() throws SQLException {
        try (var root = DriverManager.getConnection(fixture.mysql.getJdbcUrl(), "root", fixture.mysql.getPassword());
                var result =
                        root.createStatement().executeQuery("SELECT COUNT(*) FROM information_schema.innodb_trx")) {
            result.next();
            return result.getLong(1);
        }
    }

    long rows(String table, long conversation) {
        return fixture.jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE conversation_id = ?", Long.class, conversation);
    }

    /**
     * The quoting send's request opens its own transaction: a refusal writes neither the message nor its quotes, a
     * statement that fails part-way (a repeated request, a number used already) is rolled back on its connection,
     * and no transaction stays open on a pooled connection.
     */
    @Test
    void aQuotingSendWritesItsMessageAndQuotesTogetherOrNothing() throws SQLException {
        long c = fixture.direct();
        var sources = sources(c, 2);
        long messages = rows("message", c);
        var missing = handle(frame(c, quoting(List.of(sources.getFirst(), "999999"))));
        assertEquals("messageRejected", missing.get("type"), missing.toString());
        assertTrue(missing.toString().contains("NOT_FOUND"), missing.toString());
        assertEquals(messages, rows("message", c));
        assertEquals(0L, rows("message_quote", c));
        assertEquals(0L, openTransactions());

        var repeated = frame(c, quoting(sources));
        long first = seqOf(handle(repeated));
        assertEquals(first, seqOf(handle(repeated)));
        assertEquals(0L, openTransactions());
        assertEquals(2L, rows("message_quote", c));

        loseWrites(c, 1);
        long recovered = seqOf(handle(frame(c, quoting(sources.subList(0, 1)))));
        assertTrue(recovered > first, recovered + " after " + first);
        assertEquals(0L, openTransactions());
        assertEquals(3L, rows("message_quote", c));
        fixture.runDeferred();
        assertEquals(
                0L,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM message_quote q LEFT JOIN message m"
                                + " ON m.conversation_id = q.conversation_id AND m.id = q.message_id"
                                + " WHERE q.conversation_id = ? AND m.id IS NULL",
                        Long.class,
                        c));
    }

    String upload(long conversation, String name) throws Exception {
        byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
        String sha =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var intent = fixture.attachments.create(
                FIRST,
                new AttachmentService.Request(
                        "" + conversation, UUID.randomUUID().toString(), name, "text/plain", bytes.length, sha));
        String id = intent.get("attachmentId").toString();
        String capability = java.net
                .URI
                .create(intent.get("uploadUrl").toString())
                .getQuery()
                .substring("capability=".length());
        fixture.attachments.upload(
                conversation,
                ChatValues.id(id),
                capability,
                "text/plain",
                AttachmentService.disposition(name),
                new ByteArrayInputStream(bytes));
        return id;
    }

    /**
     * Sends with attachments and forwarded sources keep their own transaction: they lock and bind upload rows and
     * copy references, which one conditional insert cannot do. Their costs are recorded, not budgeted to 2.
     */
    @Test
    void attachingAndForwardingSendsCostWhatTheyCostBefore() throws Exception {
        long c = fixture.direct();
        long target = group(3);
        handle(frame(c, "warm up"));
        handle(frame(target, "warm up"));
        fixture.runDeferred();
        var attaching =
                sendDeferred(frame(c, new MessageContent("markdown", "files", List.of(), List.of(upload(c, "a.txt")))));
        fixture.runDeferred();
        var forwarding = sendDeferred(frame(
                target,
                new MessageContent(
                        "markdown",
                        "",
                        List.of(),
                        List.of(),
                        null,
                        new ForwardSource("" + c, sources(c, 1), ForwardMode.MERGED))));
        fixture.runDeferred();
        report("send attaching", 1, attaching);
        report("send forwarding", 1, forwarding);
    }

    long seqOf(Map<String, Object> reply) {
        assertEquals("messageAccepted", reply.get("type"), reply.toString());
        var receipt = (Map<?, ?>) ((Map<?, ?>) reply.get("data")).get("receipt");
        return Long.parseLong(receipt.get("seq").toString());
    }

    Map<String, Object> sendMentioning(long conversation, List<String> mentions) {
        var request = new SendMessageRequest(
                UUID.randomUUID().toString(),
                Instant.now().truncatedTo(ChronoUnit.SECONDS),
                new MessageContent("markdown", "mentioning", mentions, List.of()));
        var data = (ObjectNode) fixture.db.json.valueToTree(request);
        data.put("conversationId", Long.toString(conversation));
        var frame = fixture.db.json.createObjectNode();
        frame.put("type", "sendMessage");
        frame.put("id", UUID.randomUUID().toString());
        frame.set("data", data);
        return handle(frame);
    }

    /**
     * The one round trip after the push does what the separate statements did: the conversation's last number,
     * activity time and @all marker, the sender's read position, the mentioned member's marker, the delivered state
     * and the search index task.
     */
    @Test
    void theWritesAfterThePushMoveTheConversationAndTheMarkers() {
        long c = group(3);
        jdbc("UPDATE conversation SET updated_at = '2001-01-01' WHERE id = ?", c);
        long mentioning = seqOf(sendMentioning(c, List.of("2")));
        assertEquals(mentioning, longOf("SELECT last_seq FROM conversation WHERE id = ?", c));
        assertEquals(1L, longOf("SELECT COUNT(*) FROM conversation WHERE id = ? AND updated_at > '2001-01-02'", c));
        assertEquals(
                mentioning,
                longOf("SELECT read_seq FROM conversation_member WHERE conversation_id = ? AND user_id = 1", c));
        assertEquals(
                mentioning,
                longOf(
                        "SELECT last_mention_seq FROM conversation_member WHERE conversation_id = ? AND user_id = 2",
                        c));
        assertEquals(
                0L,
                longOf(
                        "SELECT last_mention_seq FROM conversation_member WHERE conversation_id = ? AND user_id = 5",
                        c));
        assertEquals(0L, longOf("SELECT last_mention_all_seq FROM conversation WHERE id = ?", c));
        long all = seqOf(sendMentioning(c, List.of("all")));
        assertEquals(all, longOf("SELECT last_mention_all_seq FROM conversation WHERE id = ?", c));
        assertEquals(all, longOf("SELECT last_seq FROM conversation WHERE id = ?", c));
        assertEquals(0L, longOf("SELECT COUNT(*) FROM message WHERE conversation_id = ? AND fanout_state = 0", c));
        assertEquals(
                2L,
                longOf(
                        "SELECT COUNT(*) FROM message_index_task t JOIN message m"
                                + " ON m.conversation_id = t.conversation_id AND m.id = t.message_id"
                                + " WHERE t.conversation_id = ? AND m.kind = 'user' AND t.state = 'pending'",
                        c));
    }

    void jdbc(String sql, long conversation) {
        fixture.jdbc.update(sql, conversation);
    }

    long longOf(String sql, long conversation) {
        return fixture.jdbc.queryForObject(sql, Long.class, conversation);
    }

    long highest(long conversation) {
        return fixture.jdbc.queryForObject(
                "SELECT MAX(seq) FROM message WHERE conversation_id=?", Long.class, conversation);
    }

    /** Valkey loses recent writes, as after a restart or a failover: the counter goes back below the stored numbers. */
    void loseWrites(long conversation, long below) {
        fixture.redis
                .opsForValue()
                .set(ValkeyConversationSequences.key(conversation), Long.toString(highest(conversation) - below));
    }

    /** 09 section 12 rule 8: after lost writes a send still succeeds, above every stored number (6.3). */
    @Test
    void aSendAfterTheCounterLostWritesIsNumberedAboveTheStoredMessages() {
        long c = fixture.direct();
        var repeated = frame(c, "the first");
        long original = seqOf(handle(repeated));
        for (int i = 0; i < 3; i++) {
            handle(frame(c, "before the loss " + i));
        }
        long stored = highest(c);

        loseWrites(c, 2);
        long recovered = seqOf(handle(frame(c, "after the loss")));
        assertTrue(recovered > stored, recovered + " after " + stored);
        assertTrue(seqOf(handle(frame(c, "and the next"))) > recovered);

        // The same request sent again while the counter is behind answers its first receipt, numbered as it was.
        loseWrites(c, 3);
        assertEquals(original, seqOf(handle(repeated)));
        assertEquals(
                6,
                fixture.jdbc.queryForObject(
                        "SELECT COUNT(*) FROM message WHERE conversation_id=? AND kind='user'", Integer.class, c));
    }

    /** An Agent reply never recovers inside its turn's transaction: a used number ends it for the caller to retry. */
    @Test
    void aTurnReplyWithAUsedNumberEndsItsTransaction() {
        long c = fixture.group("replies");
        long trigger = fixture.send(c, FIRST, "a question");
        long used = highest(c);
        var agent = new ChatActor(ReadFixture.AGENT, UserType.AGENT, FIRST.id());
        var content = new MessageContent("markdown", "an answer", List.of(), List.of());
        assertThrows(
                MessageService.SequenceTaken.class,
                () -> fixture.db
                        .transactions()
                        .execute(status -> fixture.messages.appendTurn(agent, c, used, 77, trigger, content)));
        fixture.sequences.recover(c);
        var reply = fixture.db
                .transactions()
                .execute(status ->
                        fixture.messages.appendTurn(agent, c, fixture.messages.nextSeq(c), 77, trigger, content));
        assertTrue(reply.seq() > used);
    }
}
