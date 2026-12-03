package com.duofolk.chat.messaging;

import com.duofolk.chat.connection.ChatConnectionEvents;
import com.duofolk.chat.messaging.ValkeyRounds.Cost;
import com.duofolk.chat.messaging.dto.CreateGroupRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.duofolk.chat.messaging.ReadFixture.FIRST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What marking a conversation read and listing conversations cost (09 section 8.2): a read over the web channel,
 * and a page of 1 and of 20 conversations, whose newest message the viewer deleted, so that each summary falls back to
 * an older one. The HTTP authentication of a list request is added to its count.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConversationListAccessIT {
    /** 09 section 8.2: the frame check, then the read position and the unread count. */
    static final int READ_BUDGET = 3;
    /** 09 section 8.2, with the HTTP authentication. */
    static final int LIST_BUDGET = 8;
    /** The gateway's authentication of the list request. */
    static final int AUTHENTICATION = 1;

    ReadFixture fixture;
    ValkeyRounds rounds;
    ChatConnectionEvents events;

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
        fixture.people(40);
        fixture.session();
        events = fixture.events();
    }

    JsonNode markRead(long conversation, long seq) {
        var frame = fixture.db.json.createObjectNode();
        frame.put("type", "markRead");
        frame.put("id", UUID.randomUUID().toString());
        var data = frame.putObject("data");
        data.put("conversationId", Long.toString(conversation));
        data.put("seq", Long.toString(seq));
        return frame;
    }

    @Test
    void aReadCostsTheFrameCheckAndTwoStatements() throws Exception {
        long c = fixture.direct();
        for (int i = 0; i < 5; i++) {
            fixture.send(c, ReadFixture.SECOND, "unread " + i);
        }
        fixture.runDeferred();
        fixture.defer = true;
        var reply = new AtomicReference<Map<String, Object>>();
        var cost =
                rounds.measure(fixture.counter, () -> reply.set(events.checkedFrame(ReadFixture.TAB, markRead(c, 3))));
        fixture.defer = false;
        cost.report("read", 1);
        assertEquals("readMarked", reply.get().get("type"), reply.get().toString());
        assertTrue(cost.roundTrips() <= READ_BUDGET, cost.toString());
    }

    /** Direct conversations with the peer's message and then the viewer's own, which the viewer deleted. */
    void directs(int count) {
        for (long peer = 7; peer < 7 + count; peer++) {
            long c = fixture.direct(1, peer);
            fixture.send(c, new ChatActor(peer, ReadFixture.FIRST.type(), null), "from the peer");
            long own = fixture.send(c, FIRST, "deleted by its sender");
            fixture.messages.delete(FIRST, c, own);
        }
        fixture.runDeferred();
    }

    Cost list() throws Exception {
        return rounds.measure(fixture.counter, () -> fixture.queries.list(FIRST, null, null, null, 20));
    }

    @Test
    void aListCostsTheSameForOneAndTwentyConversations() throws Exception {
        directs(1);
        var one = list();
        one.report("list", 1);
        directs(19);
        var twenty = list();
        twenty.report("list", 20);

        assertEquals(one, twenty, "the page does not grow with its conversations");
        assertTrue(twenty.roundTrips() + AUTHENTICATION <= LIST_BUDGET, twenty.toString());
    }

    @Test
    void aListOfDirectConversationsAndGroupsStaysInItsBudget() throws Exception {
        directs(10);
        for (int i = 0; i < 10; i++) {
            long g = fixture.groups.create(
                    FIRST, new CreateGroupRequest(UUID.randomUUID().toString(), "g" + i, List.of("2", "5")));
            fixture.send(g, ReadFixture.SECOND, "in the group");
        }
        fixture.runDeferred();
        var mixed = list();
        mixed.report("list of directs and groups", 20);
        assertTrue(mixed.roundTrips() + AUTHENTICATION <= LIST_BUDGET, mixed.toString());
    }

    Map<?, ?> summary(long conversation) {
        return (Map<?, ?>) ((List<?>)
                        fixture.queries.list(FIRST, null, null, null, 20).get("items"))
                .stream()
                        .filter(item -> ((Map<?, ?>) item).get("id").equals(Long.toString(conversation)))
                        .findFirst()
                        .orElseThrow();
    }

    /** 09 section 6.5: others' normal messages after the read position count; own, recalled, deleted ones do not. */
    @Test
    void unreadCountsOnlyWhatOthersSentThatTheReaderStillSees() {
        long c = fixture.direct();
        // Sending marks the sender's own message read, so the reader writes first.
        fixture.send(c, FIRST, "my own");
        long first = fixture.send(c, ReadFixture.SECOND, "one");
        fixture.send(c, ReadFixture.SECOND, "two");
        long recalled = fixture.send(c, ReadFixture.SECOND, "recalled");
        fixture.messages.recall(ReadFixture.SECOND, c, recalled);
        long deleted = fixture.send(c, ReadFixture.SECOND, "deleted for the reader");
        fixture.messages.delete(FIRST, c, deleted);
        fixture.send(c, ReadFixture.SECOND, "three");
        assertEquals(3, summary(c).get("unread"));

        long firstSeq = fixture.jdbc.queryForObject(
                "SELECT seq FROM message WHERE conversation_id=? AND id=?", Long.class, c, first);
        long before = fixture.inbox.current(FIRST.id());
        var read = fixture.queries.read(FIRST, c, firstSeq);
        assertEquals(new ConversationQueries.Read(firstSeq, 2), read);
        var events = fixture.inbox.read(FIRST.id(), before, 10).events();
        assertEquals("read", events.getLast().get("kind"));
        assertEquals(2, ((Number) events.getLast().get("unread")).intValue());
        assertEquals(Long.toString(firstSeq), events.getLast().get("readSeq"));
        // Reading the same position again neither moves it nor tells the other tabs.
        assertEquals(read, fixture.queries.read(FIRST, c, firstSeq - 1));
        assertEquals(
                events.size(),
                fixture.inbox.read(FIRST.id(), before, 10).events().size());
        // A position past every number stops at the highest one.
        assertEquals(0, fixture.queries.read(FIRST, c, 1_000_000).unread());
        assertEquals(
                fixture.jdbc.queryForObject("SELECT MAX(seq) FROM message WHERE conversation_id=?", Long.class, c),
                fixture.queries.read(FIRST, c, 1_000_000).readSeq());
    }

    @Test
    void unreadStopsCountingAtOneHundred() {
        long c = fixture.direct();
        for (int i = 0; i < 105; i++) {
            fixture.send(c, ReadFixture.SECOND, "message " + i);
        }
        assertEquals(100, summary(c).get("unread"));
    }

    long sortedRows() {
        return fixture.jdbc.queryForObject("SHOW GLOBAL STATUS LIKE 'Sort_rows'", (rs, i) -> rs.getLong(2));
    }

    /**
     * The newest message and the unread count step along (conversation_id, seq) from the end and from the read
     * position: they sort nothing, however many messages the conversation has. On the test host MySQL chose the
     * primary key instead and sorted every message of a busy group with its content on each list request.
     */
    @Test
    void theNewestMessageAndTheUnreadCountSortNothing() {
        long c = fixture.direct();
        fixture.jdbc.update(
                "INSERT INTO message(conversation_id, id, seq, kind, sender_id, sender_type, content, mentions,"
                        + " sent_at) SELECT ?, 900000 + n, 1000 + n, 'user', 2, 'human',"
                        + " JSON_OBJECT('text', REPEAT('x', 500)), '[]', UTC_TIMESTAMP(3)"
                        + " FROM (WITH RECURSIVE s(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM s"
                        + " WHERE n < 900) SELECT n FROM s) numbers",
                c);
        var users = List.of(FIRST.id(), ReadFixture.SECOND.id());
        long before = sortedRows();
        var latest = fixture.mappers.lists.listLatest(users, List.of(c), fixture.db.messageCutoff());
        var unread = fixture.mappers.lists.listUnread(users, List.of(c), fixture.db.messageCutoff(), 100);
        // The status query itself sorts nothing.
        assertEquals(0, sortedRows() - before);
        assertEquals(2, latest.size());
        assertTrue(latest.stream().allMatch(m -> m.getSeq() == 1900), latest.toString());
        assertEquals(2, unread.size());
    }
}
