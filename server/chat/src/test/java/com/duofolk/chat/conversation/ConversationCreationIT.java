package com.duofolk.chat.conversation;

import com.duofolk.chat.ChatTestDb;
import com.duofolk.chat.events.AccountEventWork;
import com.duofolk.chat.events.RecordingReceipts;
import com.duofolk.chat.messaging.ChatTestSupport;
import com.duofolk.chat.messaging.ConversationQueries;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestSchema;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConversationCreationIT {
    private MySQLContainer<?> mysql;
    private JdbcTemplate jdbc;
    private ChatTestDb mappers;
    private DataSourceTransactionManager manager;
    private ChatTestDb.AccountEvents events;
    private RecordingReceipts receipts;
    private ChatTestSupport.MemoryInbox streams;
    private ChatTestSupport.Accounts accounts;
    private ChatTestSupport.Turns turns;
    private com.duofolk.chat.messaging.ConversationStore db;
    private ConversationQueries queries;
    private final AtomicLong ids = new AtomicLong(900000);
    private final JsonMapper json = JacksonDefaults.mapper();
    private static final Instant OCCURRED = Instant.parse("2026-11-02T08:00:00Z");

    @BeforeAll
    void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql()
                .withDatabaseName("chat_creation")
                // As application.yml: a send and a delivery send several statements at once.
                .withUrlParam("allowMultiQueries", "true");
        mysql.start();
        var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        jdbc = new JdbcTemplate(source);
        mappers = new ChatTestDb(jdbc);
        manager = new DataSourceTransactionManager(source);
        TestSchema.apply(source, "chat");
        // Creation announces new conversations through the change streams.
        db = mappers.store(ids::incrementAndGet, json, manager);
        accounts = new ChatTestSupport.Accounts();
        for (long user : List.of(11L, 12L, 31L, 32L)) {
            accounts.add(user, "human", null);
        }
        turns = new ChatTestSupport.Turns();
        mappers.beans.addBean("turns", turns);
        var attachments = mappers.attachments(
                db, accounts, new ChatTestSupport.Objects(), "https://example.org", "/chat", "secret", 1024);
        var view = mappers.view(db, accounts, attachments, turns);
        streams = mappers.delivery(db, view, new ChatTestSupport.Push(), new SimpleMeterRegistry());
        mappers.beans.addBean(
                "queries",
                queries = mappers.queries(
                        db, accounts, attachments, turns, view, mappers.summaries(db), mappers.history(db, view)));
        restartWorkers();
    }

    /** A new process: new services, and counters that start again from the database. */
    private void restartWorkers() {
        mappers.sequences.clear();
        receipts = new RecordingReceipts();
        var creation = mappers.creation(ids::incrementAndGet, json, accounts);
        var groups = mappers.groupService(db, accounts, turns);
        var lifecycle = mappers.lifecycle(db, groups, turns, new ChatTestSupport.Push(), creation, receipts, 7);
        events = new ChatTestDb.AccountEvents(
                new com.duofolk.chat.events.AccountEventHandler(
                        mappers.accountEvents, creation, lifecycle, db, json, 7),
                lifecycle);
    }

    @BeforeEach
    void reset() {
        streams.clear();
        for (String table : List.of(
                "chat_account_event",
                "chat_lifecycle_gate",
                "chat_lifecycle_operation",
                "message",
                "conversation_member",
                "conversation")) {
            jdbc.execute("TRUNCATE TABLE " + table);
        }
        restartWorkers();
    }

    @AfterAll
    void close() {
        if (mysql != null) {
            mysql.stop();
        }
    }

    /** Applies the event as delivered again and again until it commits, as RocketMQ does after a failure. */
    private void delivered(String body, String task) {
        for (int attempt = 1; ; attempt++) {
            try {
                events.apply(body, properties(task));
                return;
            } catch (DataAccessException failure) {
                if (attempt == 5) {
                    throw failure;
                }
            }
        }
    }

    @Test
    void concurrentDeliveriesOfTwoEventsOfOnePairCreateOneConversationAndEachNoticeOnce() throws Exception {
        var gate = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = new ArrayList<Future<?>>();
            for (int i = 0; i < 10; i++) {
                String event = "event-" + (i % 2);
                String body = friendship(event, i % 2 == 0 ? 1 : 2, true);
                results.add(workers.submit(() -> {
                    gate.await();
                    delivered(body, event + "-task");
                    return null;
                }));
            }
            gate.countDown();
            for (var result : results) {
                result.get(15, TimeUnit.SECONDS);
            }
        }
        assertEquals(1, count("conversation"));
        assertEquals(2, count("conversation_member"));
        assertEquals(2, count("chat_account_event"));
        // Attempts that collided and were delivered again leave gaps in the numbers.
        var seqs = jdbc.queryForList("SELECT seq FROM message ORDER BY seq", Long.class);
        assertEquals(2, seqs.size());
        assertEquals(1L, seqs.getFirst(), "the attempt that created the conversation numbered its notice 1");
        // Each notice was delivered once to each member's change stream.
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM message WHERE fanout_state=0", Long.class));
    }

    @Test
    void aRedeliveredEventChangesNothing() {
        String body = friendship("event-1", 1, true);
        events.apply(body, properties("task-1"));
        var members = jdbc.queryForList("SELECT membership_id FROM conversation_member ORDER BY user_id", Long.class);
        restartWorkers();
        events.apply(body, properties("task-1"));
        // The same event under another task, as a second target of the source would deliver it.
        events.apply(body, properties("task-2"));
        assertEquals(1, count("message"));
        assertEquals(1, count("chat_account_event"));
        assertEquals(
                members,
                jdbc.queryForList("SELECT membership_id FROM conversation_member ORDER BY user_id", Long.class));
    }

    @Test
    void membersAreRecordedWithTheirAccountTypeAndAnUnavailableAccountServiceFailsTheDelivery() {
        String body = agentCreated("typed", 31);
        var owner = accounts.users.remove(31L);
        // The account read fails before the transaction, so nothing is written and the event is delivered again.
        assertThrows(RuntimeException.class, () -> events.apply(body, properties("typed-task")));
        assertEquals(0, count("conversation_member"));
        assertEquals(0, count("chat_account_event"));
        accounts.users.put(31L, owner);
        events.apply(body, properties("typed-task"));
        assertEquals(List.of("human"), jdbc.queryForList("SELECT user_type FROM conversation_member", String.class));
        assertEquals(0L, jdbc.queryForObject("SELECT second_user_id FROM conversation", Long.class));
        assertEquals(0, count("message WHERE fanout_state=0"));
        assertEquals(1, streams.of(31, "messageCreated").size(), "A system conversation member is a person");
    }

    @Test
    void aFailedTransactionRollsBackTheEventRowConversationMembersAndNoticeTogether() {
        String body = agentCreated("event-1", 31);
        jdbc.execute("ALTER TABLE message ADD CONSTRAINT reject_notice CHECK (content->>'$.type' <> 'agentCreated')");
        try {
            assertThrows(DataAccessException.class, () -> events.apply(body, properties("task-1")));
        } finally {
            jdbc.execute("ALTER TABLE message DROP CHECK reject_notice");
        }
        for (String table : List.of("conversation", "conversation_member", "message", "chat_account_event")) {
            assertEquals(0, count(table), table);
        }
        events.apply(body, properties("task-1"));
        assertEquals(1, count("message"));
        // The next notice goes to the same system conversation, numbered after the first.
        events.apply(agentCreated("event-2", 31), properties("task-2"));
        assertEquals(1, count("conversation"));
        assertEquals(List.of(1L, 2L), jdbc.queryForList("SELECT seq FROM message ORDER BY seq", Long.class));
        assertEquals(2L, jdbc.queryForObject("SELECT last_seq FROM conversation", Long.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theFirstMessageEachMemberSeesCarriesTheirSummaryReadInOneBatch() {
        accounts.friend(11, 12);
        events.apply(friendship("added", 1, true), properties("added-task"));
        long conversation = jdbc.queryForObject("SELECT id FROM conversation", Long.class);
        for (long viewer : List.of(11L, 12L)) {
            long peer = viewer == 11 ? 12 : 11;
            var summary = (Map<String, Object>)
                    streams.pushed(viewer, "messageCreated").getFirst().get("conversation");
            assertEquals(queries.summaryFor(viewer, conversation), summary, "the summary a list request returns");
            assertEquals(
                    Map.of("id", "" + peer, "type", "human", "nickname", "User " + peer, "remark", "Private " + peer),
                    summary.get("peer"));
            assertEquals("1", summary.get("lastSeq"));
            assertNull(
                    streams.of(viewer, "messageCreated").getFirst().get("conversation"),
                    "only the push carries it, a synchronized event does not");
        }

        // The remover sees the conversation again from the new notice on; the peer has seen it all along. The
        // removal took number 2 as the boundary of the remover's view, so the new notice is number 3.
        events.apply(removal("removed", 11, 5, 8), properties("removed-task"));
        events.apply(friendship("readded", 9, true), properties("readded-task"));
        var remover = streams.pushed(11, "messageCreated").getLast();
        assertEquals("3", ((Map<String, Object>) remover.get("conversation")).get("lastSeq"));
        assertNull(streams.pushed(12, "messageCreated").getLast().get("conversation"));

        long one = statements(() -> queries.summariesFor(conversation, List.of(11L), null, Set.of(), Runnable::run));
        long both =
                statements(() -> queries.summariesFor(conversation, List.of(11L, 12L), null, Set.of(), Runnable::run));
        assertEquals(one, both, "the reads do not grow with the members");
    }

    private long statements(Runnable action) {
        String questions = "SHOW GLOBAL STATUS LIKE 'Questions'";
        long before = jdbc.queryForObject(questions, (rs, i) -> rs.getLong(2));
        action.run();
        return jdbc.queryForObject(questions, (rs, i) -> rs.getLong(2)) - before;
    }

    @Test
    void removalBeforeAdditionDoesNotReviveFriendshipAndReaddingKeepsIdentityAndHistory() {
        events.apply(removal("removed", 11, 4, 7), properties("removed-task"));
        long conversation = jdbc.queryForObject("SELECT id FROM conversation", Long.class);
        events.apply(friendship("old-add", 2, true), properties("old-add-task"));
        assertEquals(0, jdbc.queryForObject("SELECT relationship_active+0 FROM conversation", Integer.class));
        assertEquals(4L, jdbc.queryForObject("SELECT first_relation_version FROM conversation", Long.class));
        assertEquals(1, count("message"), "An independent old notice is still recorded once");
        events.apply(friendship("readded", 8, true), properties("readded-task"));
        assertEquals(conversation, jdbc.queryForObject("SELECT id FROM conversation", Long.class));
        assertEquals(1, jdbc.queryForObject("SELECT relationship_active+0 FROM conversation", Integer.class));
        assertEquals(2, count("message"));
        assertEquals(2, count("conversation_member"));
    }

    @Test
    void removerLosesHistoryAndEntryWhileThePeerKeepsAReadOnlyHistory() {
        events.apply(friendship("added", 1, true), properties("added-task"));
        long conversation = jdbc.queryForObject("SELECT id FROM conversation", Long.class);
        insertMessage(conversation, ids.incrementAndGet(), 2, "before-removal", 0);
        jdbc.update("UPDATE conversation SET last_seq=2 WHERE id=?", conversation);
        events.apply(removal("removed", 11, 5, 8), properties("removed-task"));
        // The removal took number 3 as its boundary: the remover sees from 4 on.
        var remover = member(conversation, 11);
        assertEquals(4L, number(remover, "visible_from_seq"));
        assertEquals(3L, number(remover, "hidden_at_seq"));
        assertEquals(3L, number(remover, "read_seq"));
        var peer = member(conversation, 12);
        assertEquals(1L, number(peer, "visible_from_seq"));
        assertNull(peer.get("hidden_at_seq"));
        assertEquals(2, count("message"), "The peer's history is retained");
        assertEquals(2L, jdbc.queryForObject("SELECT last_seq FROM conversation", Long.class));

        events.apply(removal("late-removal", 12, 3, 6), properties("late-removal-task"));
        assertEquals(1L, number(member(conversation, 12), "visible_from_seq"), "A stale removal changes no view");

        events.apply(friendship("readded", 9, true), properties("readded-task"));
        assertEquals(4L, jdbc.queryForObject("SELECT last_seq FROM conversation", Long.class));
        assertEquals(
                4L,
                number(member(conversation, 11), "visible_from_seq"),
                "Re-adding shows the remover only the new friendship notice");
    }

    @Test
    void theHandlerValidatesDeliveryPropertiesAndReportsOnlyAnAgentCleanup() {
        String body = agentCreated("agent-created", 31);
        for (var change : Map.of("target", "other", "purpose", "other", "recoveryGeneration", "6", "taskId", "a b")
                .entrySet()) {
            var invalid = new HashMap<>(properties("source-1"));
            invalid.put(change.getKey(), change.getValue());
            assertThrows(IllegalArgumentException.class, () -> events.apply(body, invalid));
        }
        assertEquals(0, count("chat_account_event"));
        events.apply(body, properties("source-1"));
        assertEquals(1, count("message"));
        assertTrue(receipts.sent.isEmpty(), "An ordinary event has no receipt");

        String lifecycle = event(
                "cleanup-event",
                "AgentStatusChanged",
                "agent",
                "32",
                "2",
                Map.of("agentId", "32", "ownerId", "31", "status", "deactivated", "operationId", "cleanup"));
        events.apply(lifecycle, properties("cleanup-task"));
        assertEquals(
                "LIFECYCLE",
                jdbc.queryForObject("SELECT state FROM chat_account_event WHERE task_id='cleanup-task'", String.class));
        assertEquals(
                List.of(new com.duofolk.chat.events.AccountEventReceiptClient.Receipt(
                        "cleanup-task", "cleanup-event", 7)),
                receipts.sent);
        // A type this version does not handle is kept without effects.
        events.apply(event("future", "FutureAccountEvent", "user", "31", "3", Map.of()), properties("future-task"));
        assertEquals(
                "DEFERRED",
                jdbc.queryForObject("SELECT state FROM chat_account_event WHERE task_id='future-task'", String.class));
    }

    @Test
    void aReceivedEventIsAcknowledgedOnlyAfterItsTransactionCommitted() throws Exception {
        var acknowledged = new ConcurrentLinkedQueue<String>();
        var work = new AccountEventWork(events.handler(), events.lifecycle(), new SimpleMeterRegistry());
        work.receive(friendship("added", 3, true), properties("added-task"), () -> acknowledged.add("added-task"));
        // A message for another generation is refused, so it stays unacknowledged and is delivered again.
        var foreign = new HashMap<>(properties("foreign-task"));
        foreign.put("recoveryGeneration", "6");
        work.receive(
                event("foreign", "UserRegistered", "user", "51", "1", Map.of("userId", "51")),
                foreign,
                () -> acknowledged.add("foreign-task"));
        work.close();
        // A failed transaction is not acknowledged either.
        jdbc.execute("ALTER TABLE message ADD CONSTRAINT reject_notice CHECK (content->>'$.type' <> 'agentCreated')");
        try {
            var failing = new AccountEventWork(events.handler(), events.lifecycle(), new SimpleMeterRegistry());
            failing.receive(
                    agentCreated("rejected", 31), properties("rejected-task"), () -> acknowledged.add("rejected"));
            failing.close();
        } finally {
            jdbc.execute("ALTER TABLE message DROP CHECK reject_notice");
        }
        assertEquals(List.of("added-task"), List.copyOf(acknowledged));
        assertEquals(1, count("conversation"));
    }

    @Test
    void registrationCreatesNoEmptySystemConversation() {
        events.apply(
                event("registration", "UserRegistered", "user", "51", "1", Map.of("userId", "51")), properties("z"));
        assertEquals(0, count("conversation"));
        assertEquals(0, count("chat_account_event"), "an event without effects needs no row");
    }

    @Test
    void schemaEnforcesConversationScopedUniquenessAndContainsNoForeignKeys() {
        events.apply(friendship("constraints", 1, true), properties("constraints-task"));
        long conversation = jdbc.queryForObject("SELECT id FROM conversation", Long.class);
        assertThrows(DataAccessException.class, () -> jdbc.update("""
            INSERT INTO conversation_member(conversation_id,user_id,membership_id,user_type,joined_at)
            VALUES (?,11,123,'human',UTC_TIMESTAMP(3))
            """, conversation));
        // One direct conversation per pair and one system conversation per user.
        assertThrows(DataAccessException.class, () -> jdbc.update("""
            INSERT INTO conversation(id,kind,first_user_id,second_user_id,created_at,updated_at)
            VALUES (1,'direct',11,12,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """));
        jdbc.update("""
            INSERT INTO conversation(id,kind,first_user_id,second_user_id,created_at,updated_at)
            VALUES (2,'system',11,0,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """);
        assertThrows(DataAccessException.class, () -> jdbc.update("""
            INSERT INTO conversation(id,kind,first_user_id,second_user_id,created_at,updated_at)
            VALUES (3,'system',11,0,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """));
        assertThrows(DataAccessException.class, () -> jdbc.update("""
            INSERT INTO conversation(id,kind,first_user_id,second_user_id,created_at,updated_at)
            VALUES (4,'system',12,NULL,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """));
        insertMessage(conversation, 201, 2, "request", 501);
        assertThrows(DataAccessException.class, () -> insertMessage(conversation, 202, 2, "other", 502));
        assertThrows(DataAccessException.class, () -> insertMessage(conversation, 203, 3, "request", 503));
        assertThrows(DataAccessException.class, () -> insertMessage(conversation, 204, 3, "new", 501));
        insertMessage(conversation, 205, 3, "Request", 504);
        insertMessage(conversation, 206, 4, "中文😀", 505);
        assertEquals(0, jdbc.queryForObject("""
            SELECT COUNT(*) FROM information_schema.REFERENTIAL_CONSTRAINTS WHERE CONSTRAINT_SCHEMA=DATABASE()
            """, Integer.class));
        // Rows written behind the service's back stay undelivered until the scan finds them.
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM message WHERE fanout_state=0", Integer.class));
    }

    private void insertMessage(long conversation, long id, long seq, String request, long turn) {
        jdbc.update("""
            INSERT INTO message(conversation_id,id,seq,kind,sender_id,content,mentions,
            request_kind,client_request_id,turn_id,sent_at)
            VALUES (?,?,?,'user',11,'{}','[]','message',?,?,UTC_TIMESTAMP(3))
            """, conversation, id, seq, request, turn);
    }

    /** A friendship event of 11 and 12 with versions {@code version} and {@code version + 3}. */
    private String friendship(String event, long version, boolean added) {
        return event(
                event,
                added ? "FriendAdded" : "FriendRemoved",
                "user",
                "11",
                Long.toString(version),
                Map.of("userId", "11", "friendId", "12", "userVersion", version, "friendVersion", version + 3));
    }

    /** {@code remover} ends the friendship with 12 or 11; the versions are 11's and 12's. */
    private String removal(String event, long remover, long elevenVersion, long twelveVersion) {
        long other = remover == 11 ? 12 : 11;
        long own = remover == 11 ? elevenVersion : twelveVersion;
        long theirs = remover == 11 ? twelveVersion : elevenVersion;
        return event(
                event,
                "FriendRemoved",
                "user",
                Long.toString(remover),
                Long.toString(own),
                Map.of(
                        "userId",
                        Long.toString(remover),
                        "friendId",
                        Long.toString(other),
                        "userVersion",
                        own,
                        "friendVersion",
                        theirs));
    }

    private String agentCreated(String event, long owner) {
        return event(event, "AgentCreated", "agent", "32", "1", Map.of("agentId", "32", "ownerId", "" + owner));
    }

    private Map<String, String> properties(String task) {
        return Map.of("taskId", task, "purpose", "account-event", "target", "chat", "recoveryGeneration", "7");
    }

    private String event(String id, String type, String aggregate, String aggregateId, String version, Object data) {
        return json.writeValueAsString(Map.of(
                "eventId",
                id,
                "type",
                type,
                "schemaVersion",
                1,
                "aggregateType",
                aggregate,
                "aggregateId",
                aggregateId,
                "aggregateVersion",
                version,
                "occurredAt",
                OCCURRED,
                "data",
                data));
    }

    private Map<String, Object> member(long conversation, long user) {
        return jdbc.queryForMap(
                "SELECT * FROM conversation_member WHERE conversation_id=? AND user_id=?", conversation, user);
    }

    private static long number(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }
}
