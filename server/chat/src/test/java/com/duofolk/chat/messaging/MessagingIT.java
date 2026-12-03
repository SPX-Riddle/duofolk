package com.duofolk.chat.messaging;

import com.duofolk.chat.ChatTestDb;
import com.duofolk.chat.TestSettings;
import com.duofolk.chat.attachment.AttachmentService;
import com.duofolk.chat.connection.ChatConnectionEvents;
import com.duofolk.chat.connection.ConnectionContext;
import com.duofolk.chat.connection.ConnectionPush;
import com.duofolk.chat.connection.PresenceService;
import com.duofolk.chat.conversation.ConversationCreation;
import com.duofolk.chat.conversation.MemorySequences;
import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.events.AccountEventReceiptClient;
import com.duofolk.chat.events.RecordingReceipts;
import com.duofolk.chat.messaging.dto.CreateGroupRequest;
import com.duofolk.chat.messaging.dto.ForwardSource;
import com.duofolk.chat.messaging.dto.MessageContent;
import com.duofolk.chat.messaging.dto.SendMessageRequest;
import com.duofolk.chat.messaging.dto.WarningRequest;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.model.ForwardMode;
import com.duofolk.chat.search.MessageSearch;
import com.duofolk.chat.search.MessageSearchIndex;
import com.duofolk.chat.user.AccountCheck;
import com.duofolk.chat.user.TicketAuthorization;
import com.duofolk.chat.user.UserProfile;
import com.duofolk.chat.user.UserServiceClient;
import com.duofolk.chat.user.model.AccountStatus;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ApiResponse;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.data.IdGenerator;
import com.duofolk.common.redis.InMemoryRateLimitStore;
import com.duofolk.common.search.SearchIndexes;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestHttp;
import com.duofolk.common.test.TestSchema;
import com.duofolk.common.web.InternalServiceClient;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import tools.jackson.databind.node.ObjectNode;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Array;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.NClob;
import java.sql.PreparedStatement;
import java.sql.SQLClientInfoException;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.SQLXML;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Struct;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.stream.Collectors;

import static com.duofolk.chat.messaging.ChatValues.digest;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MessagingIT {
    MySQLContainer<?> mysql;
    JdbcTemplate jdbc;
    ConversationStore db;
    ChatTestDb mappers;
    HikariDataSource source;
    final AtomicLong ids = new AtomicLong(10000);
    ChatTestSupport.Accounts accounts;
    ChatTestSupport.Objects objects;
    ChatTestSupport.Turns turns;
    ChatTestSupport.Push push;
    AttachmentService attachments;
    MessageService messages;
    ConversationQueries queries;
    GroupService groups;
    ChatTestSupport.MemoryInbox inbox;
    RecordingReceipts receipts;
    MessageFanout fanout;
    ConversationNotifications notifications;
    SimpleMeterRegistry metrics;
    PlatformTransactionManager manager;
    final ChatActor human = new ChatActor(1, UserType.HUMAN, null);
    final ChatActor agent = new ChatActor(3, UserType.AGENT, 1L);

    @BeforeAll
    public void start() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql()
                // As application.yml: a send and a delivery send several statements at once.
                .withUrlParam("allowMultiQueries", "true")
                .withDatabaseName("messaging")
                .withUrlParam("connectionTimeZone", "UTC")
                .withUrlParam("forceConnectionTimeZoneToSession", "true");
        mysql.start();
        source = new HikariDataSource();
        source.setJdbcUrl(mysql.getJdbcUrl());
        source.setUsername(mysql.getUsername());
        source.setPassword(mysql.getPassword());
        source.setMaximumPoolSize(12);
        jdbc = new JdbcTemplate(source);
        mappers = new ChatTestDb(jdbc);
        TestSchema.apply(source, "chat");
        manager = new DataSourceTransactionManager(source);
        db = mappers.store(ids::incrementAndGet, JacksonDefaults.mapper(), manager);
    }

    @AfterAll
    public void stop() {
        if (source != null) {
            source.close();
        }
        if (mysql != null) {
            mysql.stop();
        }
    }

    /** Mappers on another data source that deliver through this test's fanout and change streams. */
    ChatTestDb sharing(DataSource other) {
        var shared = new ChatTestDb(new JdbcTemplate(other));
        shared.beans.addBean("fanout", fanout);
        shared.beans.addBean("inbox", inbox);
        shared.beans.addBean("notifications", notifications);
        shared.beans.addBean("turns", turns);
        shared.beans.addBean("queries", queries);
        return shared;
    }

    ConversationCreation creation() {
        return mappers.creation(ids::incrementAndGet, db.json, accounts);
    }

    /** Chat's account event handling; {@link #receipts} records the cleanup receipts it sends. */
    ChatTestDb.AccountEvents events() {
        return mappers.accountEvents(db, groups, turns, push, creation(), receipts);
    }

    @BeforeEach
    public void reset() {
        ChatTestSupport.inject(db, "messageRetentionYears", 1);
        ChatTestSupport.inject(db, "thinkingRetentionDays", 30);
        for (String table : jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE()", String.class)) {
            jdbc.execute("TRUNCATE TABLE `" + table + "`");
        }
        accounts = new ChatTestSupport.Accounts();
        for (long i = 1; i <= 6; i++) {
            accounts.add(
                    i,
                    i == 3 || i == 4 ? "agent" : "human",
                    i == 3 ? Long.valueOf(1) : i == 4 ? Long.valueOf(2) : null);
        }
        for (long i = 1; i <= 6; i++) {
            for (long j = i + 1; j <= 6; j++) {
                accounts.friend(i, j);
            }
        }
        objects = new ChatTestSupport.Objects();
        turns = new ChatTestSupport.Turns();
        push = new ChatTestSupport.Push();
        attachments = mappers.attachments(
                db, accounts, objects, "https://example.org", "/nested/chat", "test-secret", 20971520);
        mappers.beans.addBean("turns", turns);
        var view = mappers.view(db, accounts, attachments, turns);
        inbox = mappers.delivery(db, view, push, metrics = new SimpleMeterRegistry());
        fanout = mappers.beans.getBean(MessageFanout.class);
        notifications = mappers.beans.getBean(ConversationNotifications.class);
        var mutations = mappers.mutations(db, accounts, turns);
        messages = mappers.messageService(db, accounts, attachments, turns, mutations);
        var summaries = mappers.summaries(db);
        var history = mappers.history(db, view);
        queries = mappers.queries(db, accounts, attachments, turns, view, summaries, history);
        mappers.beans.addBean("queries", queries);
        groups = mappers.groupService(db, accounts, turns);
        receipts = new RecordingReceipts();
        mappers.sequences.clear();
    }

    long direct() {
        return mappers.direct(creation(), manager, 1, 3);
    }

    SendMessageRequest send(String request, String text) {
        return new SendMessageRequest(
                request,
                Instant.now().truncatedTo(ChronoUnit.SECONDS),
                new MessageContent("markdown", text, List.of(), List.of()));
    }

    /** A group message that mentions the Agent 3, so that its delivery asks the turns for a turn. */
    SendMessageRequest toAgent(String request, String text) {
        return new SendMessageRequest(
                request,
                Instant.now().truncatedTo(ChronoUnit.SECONDS),
                new MessageContent("markdown", text, List.of("3"), List.of()));
    }

    @Test
    void historyReadsWithoutATransaction() {
        long c = direct();
        int before = mappers.transactionsBegun.get();

        queries.history(new ChatActor(1, UserType.HUMAN, null), c, null, 0L, null, 50);

        assertEquals(before, mappers.transactionsBegun.get());
    }

    /** A deactivated peer's direct conversation stays readable, is listed as read-only and takes no new messages. */
    @Test
    void aDeactivatedPeerMakesTheDirectConversationReadOnly() {
        long c = direct();
        messages.send(human, c, send("before", "still active"), false);
        jdbc.update("INSERT INTO chat_lifecycle_gate(user_id, status_version, status) VALUES (3, 2, 'deactivated')");
        var p = accounts.users.get(3L);
        accounts.users.put(
                3L,
                new UserProfile(
                        p.id(),
                        p.type(),
                        p.nickname(),
                        p.language(),
                        p.avatarUrl(),
                        p.bio(),
                        p.owner(),
                        AccountStatus.DEACTIVATED));
        assertCode("USER_DEACTIVATED", () -> messages.send(human, c, send("after", "too late"), false));
        var item =
                (Map<?, ?>) ((List<?>) queries.list(human, null, null, null, 50).get("items"))
                        .stream()
                                .filter(row -> ((Map<?, ?>) row).get("id").equals(Long.toString(c)))
                                .findFirst()
                                .orElseThrow();
        assertEquals("readOnly", item.get("status"));
        assertEquals("deactivated", ((Map<?, ?>) item.get("peer")).get("status"));
        assertTrue(db.json
                .writeValueAsString(queries.history(human, c, null, 0L, null, 50))
                .contains("still active"));
        jdbc.update("UPDATE chat_lifecycle_gate SET status='active', status_version=3 WHERE user_id=3");
        messages.send(human, c, send("restored", "back again"), false);
    }

    @Test
    void quotesRespectViewerDeletionRecallJoinBoundaryAndIdempotency() {
        long c = direct();
        var original = messages.send(human, c, send("original", "private quote"), false);
        var quote = new SendMessageRequest(
                "quote",
                Instant.now(),
                new MessageContent("markdown", "reply", List.of(), List.of(), "" + original.messageId()));
        var reply = messages.send(human, c, quote, false);
        assertEquals(
                "private quote",
                ((Map<?, ?>) queries.message(c, 1, reply.messageId()).get("quote")).get("text"));
        messages.delete(human, c, original.messageId());
        assertEquals(
                Map.of("messageId", "" + original.messageId(), "available", false),
                queries.message(c, 1, reply.messageId()).get("quote"));
        assertEquals(true, ((Map<?, ?>) queries.message(c, 3, reply.messageId()).get("quote")).get("available"));
        assertEquals(reply.messageId(), messages.send(human, c, quote, false).messageId());
        assertCode(
                "NOT_FOUND",
                () -> messages.send(
                        human, c, new SendMessageRequest("new-quote", Instant.now(), quote.content()), false));
        messages.recall(human, c, original.messageId());
        assertEquals(
                false, ((Map<?, ?>) queries.message(c, 3, reply.messageId()).get("quote")).get("available"));
        assertFalse(db.json
                .writeValueAsString(queries.message(c, 3, reply.messageId()))
                .contains("private quote"));
        long other = direct();
        assertCode(
                "NOT_FOUND",
                () -> messages.send(
                        human, other, new SendMessageRequest("cross", Instant.now(), quote.content()), false));
    }

    @Test
    void multipleQuotesKeepSenderOrderAndResolvePerViewer() {
        long c = direct();
        var first = messages.send(human, c, send("quote-a", "first body"), false);
        var second = messages.send(human, c, send("quote-b", "second body"), false);
        var ids = List.of("" + second.messageId(), "" + first.messageId());
        var request = new SendMessageRequest(
                "quote-many",
                Instant.now(),
                new MessageContent("markdown", "both", List.of(), List.of(), null, null, ids));
        var reply = messages.send(human, c, request, false);
        var quotes = (List<?>) queries.message(c, 1, reply.messageId()).get("quotes");
        assertEquals(
                List.of("second body", "first body"),
                quotes.stream().map(q -> ((Map<?, ?>) q).get("text")).toList());
        assertEquals(quotes.getFirst(), queries.message(c, 1, reply.messageId()).get("quote"));
        assertEquals(reply.messageId(), messages.send(human, c, request, false).messageId());
        messages.recall(human, c, first.messageId());
        assertEquals(
                List.of(true, false),
                ((List<?>) queries.message(c, 1, reply.messageId()).get("quotes"))
                        .stream().map(q -> ((Map<?, ?>) q).get("available")).toList());
        var both = new MessageContent(
                "markdown", "x", List.of(), List.of(), "" + second.messageId(), null, List.of("" + second.messageId()));
        assertCode(
                "INVALID_ARGUMENT",
                () -> messages.send(human, c, new SendMessageRequest("quote-both", Instant.now(), both), false));
        var repeated = new MessageContent(
                "markdown",
                "x",
                List.of(),
                List.of(),
                null,
                null,
                List.of("" + second.messageId(), "" + second.messageId()));
        assertCode(
                "INVALID_ARGUMENT",
                () -> messages.send(human, c, new SendMessageRequest("quote-repeat", Instant.now(), repeated), false));
        var tooMany = new MessageContent(
                "markdown", "x", List.of(), List.of(), null, null, List.of("1", "2", "3", "4", "5", "6"));
        assertCode(
                "INVALID_ARGUMENT",
                () -> messages.send(human, c, new SendMessageRequest("quote-six", Instant.now(), tooMany), false));
    }

    /** The batched quotable check keeps every rejection of the per-source check it replaced. */
    @Test
    void aSendStillRejectsSourcesItMayNotQuote() {
        long c = groups.create(human, new CreateGroupRequest("quote-reject", "Reject", List.of("2", "5")));
        var before = messages.send(human, c, send("before", "sent before joining"), false);
        var expired = messages.send(human, c, send("expired", "expired body"), false);
        jdbc.update(
                "UPDATE message SET sent_at = sent_at - INTERVAL 2 YEAR WHERE conversation_id=? AND id=?",
                c,
                expired.messageId());
        var recalled = messages.send(human, c, send("recalled", "recalled body"), false);
        messages.recall(human, c, recalled.messageId());
        var deleted = messages.send(human, c, send("deleted", "deleted by the sender"), false);
        messages.delete(human, c, deleted.messageId());
        addHuman(c, 7, before.seq() + 1);
        var latecomer = new ChatActor(7, UserType.HUMAN, null);
        assertCode("NOT_FOUND", () -> messages.send(latecomer, c, quoting("quote-early", before.messageId()), false));
        assertCode("NOT_FOUND", () -> messages.send(human, c, quoting("quote-expired", expired.messageId()), false));
        assertCode("NOT_FOUND", () -> messages.send(human, c, quoting("quote-recalled", recalled.messageId()), false));
        assertCode("NOT_FOUND", () -> messages.send(human, c, quoting("quote-deleted", deleted.messageId()), false));
    }

    @Test
    void unreadMentionsListOnlyOthersMessagesThatMentionTheViewerOrEveryone() {
        long c = groups.create(human, new CreateGroupRequest("mentions", "Mentions", List.of("2", "3")));
        var second = new ChatActor(2, UserType.HUMAN, null);
        BiFunction<ChatActor, MessageContent, Long> say = (actor, content) -> messages.send(
                        actor, c, new SendMessageRequest(UUID.randomUUID().toString(), Instant.now(), content), false)
                .messageId();
        long plain = say.apply(human, new MessageContent("markdown", "hello", List.of(), List.of()));
        long direct = say.apply(human, new MessageContent("markdown", "@two look", List.of("2"), List.of()));
        long everyone = say.apply(human, new MessageContent("markdown", "@all", List.of("all"), List.of()));
        long own = say.apply(second, new MessageContent("markdown", "@all from me", List.of("all"), List.of()));
        long recalled = say.apply(human, new MessageContent("markdown", "@two oops", List.of("2"), List.of()));
        messages.recall(human, c, recalled);
        assertEquals(true, queries.detail(second, c, null).get("hasUnreadMention"));
        var listed = (List<?>) queries.mentions(second, c, 0, 50).get("items");
        assertEquals(
                List.of("" + direct, "" + everyone),
                listed.stream().map(item -> ((Map<?, ?>) item).get("messageId")).toList());
        assertFalse(listed.stream()
                .anyMatch(item -> ((Map<?, ?>) item).get("messageId").equals("" + plain)
                        || ((Map<?, ?>) item).get("messageId").equals("" + own)));
        var first = (Map<?, ?>) listed.getFirst();
        var page = queries.mentions(second, c, 0, 1);
        assertEquals(true, page.get("hasMore"));
        assertEquals(
                List.of("" + everyone),
                ((List<?>) queries.mentions(
                                        second,
                                        c,
                                        Long.parseLong(first.get("seq").toString()),
                                        50)
                                .get("items"))
                        .stream()
                                .map(item -> ((Map<?, ?>) item).get("messageId"))
                                .toList());
        long last =
                Long.parseLong(queries.detail(second, c, null).get("lastSeq").toString());
        queries.read(second, c, last);
        assertNull(queries.detail(second, c, null).get("hasUnreadMention"));
        assertEquals(List.of(), queries.mentions(second, c, last, 50).get("items"));
        // The owner's view: only the other human's mention of everyone counts, not their own.
        assertEquals(
                List.of("" + own),
                ((List<?>) queries.mentions(human, c, 0, 50).get("items"))
                        .stream()
                                .map(item -> ((Map<?, ?>) item).get("messageId"))
                                .toList());
        assertCode("CREDENTIAL_NOT_ALLOWED", () -> queries.mentions(agent, c, 0, 50));
    }

    @Test
    void reactionsSetDesiredStateAndNeverAllowReadOnlyOrDeletedSources() {
        long c = groups.create(human, new CreateGroupRequest("reactions", "Reactions", List.of("2", "3")));
        var message = messages.send(human, c, send("reaction-source", "hello"), false);
        var service = mappers.reactions(db, accounts, queries, notifications);
        service.set(human, c, message.messageId(), "👍", true);
        service.set(human, c, message.messageId(), "👍", true);
        assertEquals(2L, ((Number) queries.message(c, 1, message.messageId()).get("messageVersion")).longValue());
        var second = new ChatActor(2, UserType.HUMAN, null);
        service.set(second, c, message.messageId(), "👍", true);
        var reactions = (List<?>) queries.message(c, 1, message.messageId()).get("reactions");
        assertEquals(
                Map.of("emoji", "👍", "count", 2, "mine", true, "userIds", List.of("1", "2")), reactions.getFirst());
        service.set(human, c, message.messageId(), "👍", false);
        service.set(human, c, message.messageId(), "👍", false);
        assertEquals(
                false,
                ((Map<?, ?>) ((List<?>) queries.message(c, 1, message.messageId())
                                        .get("reactions"))
                                .getFirst())
                        .get("mine"));
        assertCode("CREDENTIAL_NOT_ALLOWED", () -> service.set(agent, c, message.messageId(), "👍", true));
        assertCode("INVALID_ARGUMENT", () -> service.set(human, c, message.messageId(), "invalid", true));
        assertCode("INVALID_ARGUMENT", () -> service.set(human, c, message.messageId(), "🍕", true));
        service.set(second, c, message.messageId(), "🚀", true);
        assertEquals(
                List.of("👍", "🚀"),
                ((List<?>) queries.message(c, 1, message.messageId()).get("reactions"))
                        .stream().map(value -> ((Map<?, ?>) value).get("emoji")).toList());
        messages.delete(human, c, message.messageId());
        assertCode("NOT_FOUND", () -> service.set(human, c, message.messageId(), "👍", true));
        groups.dissolve(human, c);
        assertCode("FORBIDDEN", () -> service.set(second, c, message.messageId(), "👍", false));
    }

    @Test
    void concurrentSendsGetDistinctNumbersAndSameIntentCommitsOnlyOnce() throws Exception {
        long c = direct();
        var request = send("same", "hello dfa_fake-token");
        var gate = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs = new ArrayList<Future<MessageService.Committed>>();
            for (int i = 0; i < 10; i++) {
                jobs.add(executor.submit(() -> {
                    gate.await();
                    return messages.send(human, c, request, false);
                }));
            }
            gate.countDown();
            var unique = new HashSet<Long>();
            for (var job : jobs) {
                unique.add(job.get(10, TimeUnit.SECONDS).messageId());
            }
            assertEquals(1, unique.size());
            jobs.clear();
            for (int i = 0; i < 8; i++) {
                var next = send("different-" + i, "message " + i);
                jobs.add(executor.submit(() -> messages.send(human, c, next, false)));
            }
            for (var job : jobs) {
                job.get(10, TimeUnit.SECONDS);
            }
        }
        // Every attempt of the repeated request took a number, so the numbers have gaps (09 section 6.1).
        assertEquals(
                jdbc.queryForObject("SELECT MAX(seq) FROM message WHERE conversation_id=?", Long.class, c),
                jdbc.queryForObject("SELECT last_seq FROM conversation WHERE id=?", Long.class, c));
        assertEquals(
                10L,
                jdbc.queryForObject("SELECT COUNT(DISTINCT seq) FROM message WHERE conversation_id=?", Long.class, c));
        assertEquals(
                9L,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM message WHERE conversation_id=? AND kind='user'", Long.class, c));
        assertTrue(jdbc.queryForObject(
                        "SELECT content FROM message WHERE conversation_id=? AND client_request_id='same'",
                        String.class,
                        c)
                .contains("dfa_fake-token"));
        assertCode(
                "IDEMPOTENCY_CONFLICT",
                () -> messages.send(
                        human,
                        c,
                        new SendMessageRequest(
                                "same",
                                request.requestCreatedAt(),
                                new MessageContent("markdown", "changed", List.of(), List.of())),
                        false));
    }

    long questions() {
        return jdbc.queryForObject("SHOW GLOBAL STATUS LIKE 'Questions'", (rs, i) -> rs.getLong(2));
    }

    /** The statements a send runs, its delivery included; the status query itself is one more. */
    long statements(SendMessageRequest request, long conversation) {
        long before = questions();
        messages.send(human, conversation, request, false);
        return questions() - before;
    }

    SendMessageRequest attaching(long conversation, int files) throws Exception {
        var ids = new ArrayList<String>();
        for (int i = 0; i < files; i++) {
            ids.add(upload(conversation, "file-" + i + ".txt", ("bytes " + i).getBytes()));
        }
        return new SendMessageRequest(
                UUID.randomUUID().toString(), Instant.now(), new MessageContent("markdown", "files", List.of(), ids));
    }

    SendMessageRequest forwarding(long source, List<Long> sources) {
        return new SendMessageRequest(
                UUID.randomUUID().toString(),
                Instant.now(),
                new MessageContent(
                        "markdown",
                        "",
                        List.of(),
                        List.of(),
                        null,
                        new ForwardSource(
                                "" + source,
                                sources.stream().map(Object::toString).toList(),
                                ForwardMode.MERGED)));
    }

    /** Attachments are bound, and forwarded sources copied, with the same statements however many there are. */
    @Test
    void attachmentsAndForwardedSourcesCostTheSameForOneAndFive() throws Exception {
        long source = direct();
        long target = groups.create(human, new CreateGroupRequest("batch-files", "Files", List.of("2")));
        // Both forms bind the same kinds of rows once warm.
        statements(attaching(source, 1), source);
        long one = statements(attaching(source, 1), source);
        long five = statements(attaching(source, 5), source);
        System.out.printf("ACCESS send with attachments: 1 file %d, 5 files %d MySQL statements%n", one, five);
        assertEquals(one, five, "binding five uploads costs what binding one does");

        var sources = new ArrayList<Long>();
        for (int i = 0; i < 5; i++) {
            sources.add(
                    messages.send(human, source, attaching(source, 1), false).messageId());
        }
        statements(forwarding(source, sources.subList(0, 1)), target);
        long single = statements(forwarding(source, sources.subList(0, 1)), target);
        long all = statements(forwarding(source, sources), target);
        System.out.printf("ACCESS forward with attachments: 1 source %d, 5 sources %d MySQL statements%n", single, all);
        assertEquals(single, all, "forwarding five sources with files costs what forwarding one does");
    }

    @Test
    void forwardedSnapshotsAreAuthorizedIdempotentAndKeepFilesAliveWithoutExtendingExpiry() throws Exception {
        long source = direct();
        long target = groups.create(human, new CreateGroupRequest("forward-target", "Target", List.of("2")));
        var file = upload(source, "shared.txt", "shared bytes".getBytes());
        var original = messages.send(
                human,
                source,
                new SendMessageRequest(
                        "source",
                        Instant.now(),
                        new MessageContent("markdown", "original body", List.of(), List.of(file))),
                false);
        var content = new MessageContent(
                "markdown",
                "note",
                List.of(),
                List.of(),
                null,
                new ForwardSource("" + source, List.of("" + original.messageId()), ForwardMode.MERGED));
        var request = new SendMessageRequest("forward", Instant.now(), content);
        var sent = messages.send(human, target, request, false);
        assertEquals(
                sent.messageId(), messages.send(human, target, request, false).messageId());
        var recipient = new ChatActor(2, UserType.HUMAN, null);
        var record = queries.record(recipient, target, sent.messageId(), null, null, 20);
        assertTrue(db.json.writeValueAsString(record).contains("original body"));
        assertFalse(db.json.writeValueAsString(record).contains("thinking"));
        assertEquals(
                jdbc.queryForObject(
                        "SELECT expires_at FROM message_attachment WHERE conversation_id=? AND message_id=?",
                        Timestamp.class,
                        source,
                        original.messageId()),
                jdbc.queryForObject(
                        "SELECT expires_at FROM message_attachment WHERE conversation_id=? AND message_id=?",
                        Timestamp.class,
                        target,
                        sent.messageId()));
        messages.recall(human, source, original.messageId());
        attachments.clean();
        assertEquals(1, objects.files.size());
        var ref = attachments.references(target, sent.messageId()).getFirst();
        var url = URI.create(ref.get("url").toString());
        var params = Arrays.stream(url.getQuery().split("&"))
                .map(part -> part.split("=", 2))
                .collect(Collectors.toMap(pair -> pair[0], pair -> pair[1]));
        try (var input = attachments
                .download(
                        target,
                        id(ref.get("id").toString()),
                        Long.parseLong(params.get("expires")),
                        params.get("signature"))
                .stream()) {
            assertArrayEquals("shared bytes".getBytes(), input.readAllBytes());
        }
        assertCode(
                "NOT_FOUND",
                () -> messages.send(
                        human, target, new SendMessageRequest("recalled-source", Instant.now(), content), false));
        assertCode(
                "NOT_FOUND",
                () -> queries.record(new ChatActor(5, UserType.HUMAN, null), target, sent.messageId(), null, null, 20));
        messages.delete(recipient, target, sent.messageId());
        assertCode("NOT_FOUND", () -> queries.record(recipient, target, sent.messageId(), null, null, 20));
        messages.recall(human, target, sent.messageId());
        attachments.clean();
        assertTrue(objects.files.isEmpty());
    }

    @Test
    void forwardedRecordsPageAndRejectInaccessibleOrNestedSourcesWithoutPartialWrites() {
        long source = direct();
        long target = groups.create(human, new CreateGroupRequest("record-target", "Target", List.of("2")));
        var first = messages.send(human, source, send("first", "one"), false);
        var second = messages.send(human, source, send("second", "two"), false);
        var content = new MessageContent(
                "markdown",
                "",
                List.of(),
                List.of(),
                null,
                new ForwardSource(
                        "" + source, List.of("" + first.messageId(), "" + second.messageId()), ForwardMode.MERGED));
        var record = messages.send(human, target, new SendMessageRequest("merged", Instant.now(), content), false);
        var page = queries.record(human, target, record.messageId(), null, null, 1);
        assertEquals("1", page.get("nextCursor"));
        assertTrue(db.json
                .writeValueAsString(queries.record(human, target, record.messageId(), null, "1", 1))
                .contains("two"));
        var nested = new MessageContent(
                "markdown",
                "",
                List.of(),
                List.of(),
                null,
                new ForwardSource("" + target, List.of("" + record.messageId()), ForwardMode.MERGED));
        assertCode(
                "INVALID_ARGUMENT",
                () -> messages.send(human, source, new SendMessageRequest("nested", Instant.now(), nested), false));
        messages.delete(human, source, second.messageId());
        long before = jdbc.queryForObject("SELECT COUNT(*) FROM message_forward_entry", Long.class);
        assertCode(
                "NOT_FOUND",
                () -> messages.send(human, target, new SendMessageRequest("partial", Instant.now(), content), false));
        assertEquals(before, jdbc.queryForObject("SELECT COUNT(*) FROM message_forward_entry", Long.class));
        assertCode(
                "NOT_FOUND",
                () -> messages.send(
                        new ChatActor(2, UserType.HUMAN, null),
                        target,
                        new SendMessageRequest("unowned", Instant.now(), content),
                        false));
    }

    @Test
    void requestAgePermissionsContentAndHttpTransportAreEnforced() {
        long c = direct();
        assertCode("CREDENTIAL_NOT_ALLOWED", () -> messages.send(human, c, send("http", "no fallback"), true));
        assertCode(
                "REQUEST_EXPIRED",
                () -> messages.send(
                        human,
                        c,
                        new SendMessageRequest(
                                "old",
                                Instant.now().minusSeconds(86401),
                                send("x", "x").content()),
                        false));
        assertCode(
                "REQUEST_EXPIRED",
                () -> messages.send(
                        human,
                        c,
                        new SendMessageRequest(
                                "future",
                                Instant.now().plusSeconds(301),
                                send("x", "x").content()),
                        false));
        assertCode("MESSAGE_TOO_LONG", () -> messages.send(human, c, send("large", "😀".repeat(16001)), false));
        messages.send(human, c, send("valid", "😀".repeat(16000)), false);
        unfriend(c);
        assertCode("NOT_FRIENDS", () -> messages.send(human, c, send("denied", "denied"), false));
    }

    /** The friendship removal as the user service's event applies it: the direct conversation becomes inactive. */
    void unfriend(long direct) {
        // No remover: only the relationship changes, both views stay as they are.
        var removal = new ConversationCreation.Friendship(
                1, 3, 2, 2, false, null, Instant.now().truncatedTo(ChronoUnit.SECONDS));
        var creation = creation();
        var transactions = new TransactionTemplate(manager);
        creation.commit(
                () -> creation.prepare(removal),
                prepared -> transactions.executeWithoutResult(status -> creation.write(prepared)));
    }

    @Test
    void directLookupResolvesHiddenRoomsWithoutChangingVisibilityOrReadState() {
        long conversation = direct();
        queries.hide(human, conversation);
        long before = jdbc.queryForObject(
                "SELECT read_seq FROM conversation_member WHERE conversation_id=? AND user_id=1",
                Long.class,
                conversation);
        assertEquals(Long.toString(conversation), queries.direct(human, 3, null).get("id"));
        assertEquals(Long.toString(conversation), queries.direct(human, 1, "3").get("id"));
        assertNotNull(jdbc.queryForObject(
                "SELECT hidden_at_seq FROM conversation_member WHERE conversation_id=? AND user_id=1",
                Long.class,
                conversation));
        assertEquals(
                before,
                jdbc.queryForObject(
                        "SELECT read_seq FROM conversation_member WHERE conversation_id=? AND user_id=1",
                        Long.class,
                        conversation));
        assertCode("NOT_FOUND", () -> queries.direct(new ChatActor(2, UserType.HUMAN, null), 3, null));
        assertCode("NOT_FOUND", () -> queries.direct(new ChatActor(2, UserType.HUMAN, null), 1, "3"));
    }

    @Test
    void conversationDetailUsesViewerPermissionsAndVisiblePreview() {
        long direct = direct();
        assertEquals("3", ((Map<?, ?>) queries.detail(human, direct, null).get("peer")).get("id"));
        assertEquals("1", ((Map<?, ?>) queries.detail(human, direct, "3").get("peer")).get("id"));
        assertCode("CREDENTIAL_NOT_ALLOWED", () -> queries.detail(agent, direct, "3"));
        assertCode("NOT_FOUND", () -> queries.detail(new ChatActor(2, UserType.HUMAN, null), direct, "3"));
        long group = groups.create(human, new CreateGroupRequest("detail", "Detail", List.of("2", "3")));
        var sent = messages.send(human, group, send("detail-message", "private preview sentinel"), false);
        assertTrue(
                db.json.writeValueAsString(queries.detail(human, group, null)).contains("private preview sentinel"));
        messages.delete(human, group, sent.messageId());
        assertFalse(
                db.json.writeValueAsString(queries.detail(human, group, null)).contains("private preview sentinel"));
        assertTrue(
                db.json.writeValueAsString(queries.detail(agent, group, null)).contains("private preview sentinel"));
        queries.hide(human, group);
        assertEquals("Detail", queries.detail(human, group, null).get("name"));
        assertNotNull(jdbc.queryForObject(
                "SELECT hidden_at_seq FROM conversation_member WHERE conversation_id=? AND user_id=1",
                Long.class,
                group));
        groups.remove(human, group, 2, true);
        assertCode("NOT_FOUND", () -> queries.detail(new ChatActor(2, UserType.HUMAN, null), group, null));
    }

    @Test
    void deletionAndRecallDoNotEraseReceiptsOrLeakOldContent() {
        long c = direct();
        var request = send("keep", "sensitive original");
        var message = messages.send(human, c, request, false);
        messages.delete(human, c, message.messageId());
        assertEquals(
                message.messageId(), messages.send(human, c, request, false).messageId());
        // Synchronizing keeps both events but no longer carries what the sender deleted for themselves.
        var sync = notifications.sync(1, 0, 200, Integer.MAX_VALUE);
        assertFalse(db.json.writeValueAsString(sync).contains("sensitive original"));
        var kinds = ((List<?>) sync.get("events"))
                .stream().map(e -> ((Map<?, ?>) e).get("kind")).toList();
        assertEquals(List.of("messageCreated", "messageCreated", "messageRemoved"), kinds);
        assertNotNull(queries.message(c, 3, message.messageId()));
        messages.recall(human, c, message.messageId());
        assertEquals("recalled", queries.message(c, 3, message.messageId()).get("status"));
        assertFalse(queries.message(c, 3, message.messageId()).containsKey("content"));
        assertEquals(
                message.messageId(), messages.send(human, c, request, false).messageId());
    }

    @Test
    void committedReceiptsRemainVerifiableAfterConversationBecomesReadOnly() {
        long c = direct();
        var request = send("known", "committed");
        var committed = messages.send(human, c, request, false);
        unfriend(c);
        assertEquals(
                committed.messageId(), messages.send(human, c, request, false).messageId());
        assertCode("NOT_FRIENDS", () -> messages.send(human, c, send("after", "after unfriending"), false));
        assertCode(
                "IDEMPOTENCY_CONFLICT",
                () -> messages.send(
                        human,
                        c,
                        new SendMessageRequest(
                                request.clientRequestId(),
                                request.requestCreatedAt(),
                                send("x", "changed").content()),
                        false));
        accounts.friend(1, 2);
        long group = groups.create(human, new CreateGroupRequest("readonly", "Read only", List.of("2")));
        var groupRequest = send("accepted", "before dissolution");
        var groupMessage = messages.send(human, group, groupRequest, false);
        groups.dissolve(human, group);
        assertEquals(
                groupMessage.messageId(),
                messages.send(human, group, groupRequest, false).messageId());
        assertCode("FORBIDDEN", () -> messages.send(human, group, send("fresh", "after dissolution"), false));
    }

    @Test
    void recallAndTurnFailureRollBackTheWholeConversationEffect() {
        long c = direct();
        var message = messages.send(human, c, send("one", "hello"), false);
        turns.fail = true;
        assertThrows(IllegalStateException.class, () -> messages.recall(human, c, message.messageId()));
        assertEquals("normal", queries.message(c, 1, message.messageId()).get("status"));
        long before = jdbc.queryForObject("SELECT last_seq FROM conversation WHERE id=?", Long.class, c);
        assertThrows(
                IllegalStateException.class,
                () -> db.transactions().execute(status -> {
                    messages.appendTurn(
                            agent,
                            c,
                            messages.nextSeq(c),
                            77,
                            message.messageId(),
                            send("reply", "reply").content());
                    throw new IllegalStateException("turn commit failed");
                }));
        assertEquals(before, jdbc.queryForObject("SELECT last_seq FROM conversation WHERE id=?", Long.class, c));
        assertThrows(
                IllegalStateException.class,
                () -> messages.appendTurn(
                        agent,
                        c,
                        messages.nextSeq(c),
                        78,
                        message.messageId(),
                        send("reply", "reply").content()));
    }

    @Test
    void ownersHaveExtendedRecallButUnrelatedMembersNeverGainIt() {
        long c = groups.create(human, new CreateGroupRequest("recall", "Recall", List.of("2", "3")));
        var reply = messages.send(agent, c, send("reply", "Agent reply"), true);
        jdbc.update(
                "UPDATE message SET sent_at=UTC_TIMESTAMP(3)-INTERVAL 1 HOUR WHERE conversation_id=? AND id=?",
                c,
                reply.messageId());
        assertCode("RECALL_EXPIRED", () -> messages.recall(agent, c, reply.messageId()));
        assertCode("FORBIDDEN", () -> messages.recall(new ChatActor(2, UserType.HUMAN, null), c, reply.messageId()));
        messages.recall(human, c, reply.messageId());
        assertEquals("recalled", queries.message(c, 2, reply.messageId()).get("status"));
        var expired = messages.send(agent, c, send("late", "Too late"), true);
        jdbc.update(
                "UPDATE message SET sent_at=UTC_TIMESTAMP(3)-INTERVAL 25 HOUR WHERE conversation_id=? AND id=?",
                c,
                expired.messageId());
        assertCode("RECALL_EXPIRED", () -> messages.recall(human, c, expired.messageId()));
    }

    @Test
    void groupVisibilityOwnershipMentionsAndLastHumanDeparture() {
        assertCode("NOT_AGENT_OWNER", () -> groups.create(human, new CreateGroupRequest("bad", "bad", List.of("4"))));
        long c = groups.create(human, new CreateGroupRequest("group", "Project", List.of("2", "3")));
        assertEquals(c, groups.create(human, new CreateGroupRequest("group", "Project", List.of("2", "3"))));
        var old = messages.send(human, c, send("before", "before join"), false);
        groups.invite(human, c, List.of("5"));
        assertNull(queries.message(c, 5, old.messageId()));
        assertCode(
                "MENTION_ALL_NOT_ALLOWED",
                () -> messages.send(
                        agent,
                        c,
                        new SendMessageRequest(
                                "all", Instant.now(), new MessageContent("markdown", "all", List.of("all"), List.of())),
                        true));
        groups.remove(human, c, 5, true);
        assertCode("NOT_FOUND", () -> queries.history(new ChatActor(5, UserType.HUMAN, null), c, null, 0L, null, 50));
        assertEquals(
                Map.of("type", "memberRemoved", "params", Map.of("userId", "5", "operatorId", "1")), lastNotice(c));
        groups.leave(human, c, null);
        assertEquals(Map.of("type", "memberLeft", "params", Map.of("userId", "1")), lastNotice(c));
        assertEquals(2L, jdbc.queryForObject("SELECT owner_id FROM chat_group WHERE conversation_id=?", Long.class, c));
        groups.leave(new ChatActor(2, UserType.HUMAN, null), c, null);
        assertEquals(
                "dissolved",
                jdbc.queryForObject("SELECT status FROM chat_group WHERE conversation_id=?", String.class, c));
        assertNotNull(queries.history(agent, c, null, 0L, null, 50));
        assertCode("FORBIDDEN", () -> messages.send(agent, c, send("after", "after dissolved"), true));
        assertCode("NOT_FOUND", () -> queries.history(human, c, null, 0L, null, 50));
    }

    /** The content of the conversation's newest system message. */
    private Map<?, ?> lastNotice(long c) {
        return db.json.readValue(
                jdbc.queryForObject(
                        "SELECT content FROM message WHERE conversation_id=? AND kind='system'"
                                + " ORDER BY seq DESC LIMIT 1",
                        String.class,
                        c),
                Map.class);
    }

    @Test
    void cancellationFailureCannotPartiallyRemoveMembers() {
        long c = groups.create(human, new CreateGroupRequest("group", "Group", List.of("3")));
        turns.fail = true;
        assertThrows(IllegalStateException.class, () -> groups.leave(human, c, null));
        assertEquals(
                2,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM conversation_member WHERE conversation_id=?", Integer.class, c));
        assertEquals(
                "active",
                jdbc.queryForObject("SELECT status FROM chat_group WHERE conversation_id=?", String.class, c));
    }

    @Test
    void ownerPerspectiveCannotBeUsedForSendingAndThinkingIsPrivate() {
        long c = direct();
        assertNotNull(queries.history(human, c, "3", 0L, null, 50));
        assertCode("NOT_FOUND", () -> queries.history(new ChatActor(2, UserType.HUMAN, null), c, "3", 0L, null, 50));
        assertCode("CREDENTIAL_NOT_ALLOWED", () -> queries.thinking(agent, c, 1, null));
        assertCode("NOT_FOUND", () -> queries.thinking(human, c, 1, null));
        assertCode("CREDENTIAL_NOT_ALLOWED", () -> queries.read(agent, c, 1));
    }

    @Test
    void publishedThinkingIsReadableByEveryoneWhoSeesTheReplyAndHasItsOwnRetention() {
        long c = groups.create(human, new CreateGroupRequest("thinking", "Thinking", List.of("2", "3")));
        var trigger = messages.send(new ChatActor(2, UserType.HUMAN, null), c, send("trigger", "question"), false);
        var reply = db.transactions()
                .execute(status -> messages.appendTurn(
                        agent,
                        c,
                        messages.nextSeq(c),
                        88,
                        trigger.messageId(),
                        send("reply", "public reply").content()));
        jdbc.update(
                "INSERT INTO agent_turn(conversation_id, turn_id, trigger_message_id, trigger_seq, agent_id,"
                        + " membership_id, context_epoch, context_from_seq, context_to_seq, prompt_version, state,"
                        + " trigger_sent_at, trigger_sender_id, trigger_sender_type, owner_id, model,"
                        + " reply_message_id, resolved_at, created_at, updated_at)"
                        + " SELECT conversation_id, 88, id, seq, 3, 1, 1, 1, 0, 'v1', 'replied', sent_at, 2, 'human',"
                        + " 1, 'private-model', ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)"
                        + " FROM message WHERE conversation_id=? AND id=?",
                reply.messageId(),
                c,
                trigger.messageId());
        jdbc.update(
                "INSERT INTO turn_thinking(conversation_id,turn_id,text,original_bytes,created_at) "
                        + "VALUES (?,88,'private thinking',16,UTC_TIMESTAMP(3))",
                c);
        var member = new ChatActor(2, UserType.HUMAN, null);
        assertEquals("private thinking", queries.thinking(human, c, 88, null).get("text"));
        // Not the Agent's owner, but the reply is visible to them, so its thinking is too.
        assertEquals("private thinking", queries.thinking(member, c, 88, null).get("text"));
        assertCode("NOT_FOUND", () -> queries.thinking(new ChatActor(5, UserType.HUMAN, null), c, 88, null));
        assertCode("CREDENTIAL_NOT_ALLOWED", () -> queries.thinking(agent, c, 88, null));
        messages.delete(member, c, reply.messageId());
        assertCode("NOT_FOUND", () -> queries.thinking(member, c, 88, null));
        assertFalse(db.json
                .writeValueAsString(queries.history(member, c, null, 0L, null, 50))
                .contains("private-model"));
        jdbc.update("UPDATE turn_thinking SET created_at=UTC_TIMESTAMP(3)-INTERVAL 31 DAY WHERE conversation_id=?", c);
        assertCode("NOT_FOUND", () -> queries.thinking(human, c, 88, null));
        assertNotNull(queries.message(c, 1, reply.messageId()));
        mappers.retention(db).clean();
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM turn_thinking", Integer.class));
    }

    @Test
    void configuredLimitsAreEnforcedAndRetentionQueriesAgreeWithCleanup() {
        ChatTestSupport.inject(groups, "maximum", 2);
        assertCode(
                "GROUP_FULL", () -> groups.create(human, new CreateGroupRequest("limit", "Limit", List.of("2", "3"))));
        ChatTestSupport.inject(messages, "maximumText", 3);
        long c = direct();
        assertCode("MESSAGE_TOO_LONG", () -> messages.send(human, c, send("long", "four"), false));
        var sent = messages.send(human, c, send("short", "abc"), false);
        jdbc.update("UPDATE message SET sent_at=UTC_TIMESTAMP(3)-INTERVAL 18 MONTH WHERE conversation_id=?", c);
        assertNull(queries.message(c, 1, sent.messageId()));
        ChatTestSupport.inject(db, "messageRetentionYears", 2);
        assertNotNull(queries.message(c, 1, sent.messageId()));
        mappers.retention(db).clean();
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM message WHERE conversation_id=?", Integer.class, c));
        ChatTestSupport.inject(db, "messageRetentionYears", 1);
        mappers.retention(db).clean();
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM message WHERE conversation_id=?", Integer.class, c));
    }

    @Test
    void conversationListSearchesNamesAndHiddenConversationsReturnAfterActivity() {
        long c = direct();
        assertTrue(db.json
                .writeValueAsString(queries.list(human, null, null, null, 50))
                .contains("" + c));
        assertEquals(
                1, ((List<?>) queries.list(human, null, null, "Private 3", 50).get("items")).size());
        assertEquals(1, ((List<?>) queries.list(human, null, null, "User 3", 50).get("items")).size());
        assertEquals(0, ((List<?>) queries.list(human, null, null, "agent", 50).get("items")).size());
        queries.hide(human, c);
        assertEquals(List.of(), queries.list(human, null, null, null, 50).get("items"));
        assertEquals(
                List.of("hidden"),
                inbox.of(1, "hidden").stream().map(e -> e.get("kind")).toList());
        messages.send(agent, c, send("wake", "wake"), true);
        assertEquals(1, ((List<?>) queries.list(human, null, null, null, 50).get("items")).size());
        queries.read(human, c, 9999);
        queries.read(human, c, 0);
        assertEquals(
                2L,
                jdbc.queryForObject(
                        "SELECT read_seq FROM conversation_member WHERE conversation_id=? AND user_id=1",
                        Long.class,
                        c));
        // The read position moved once; the second call changed nothing and wrote no event.
        assertEquals(
                List.of("2"),
                inbox.of(1, "read").stream().map(e -> e.get("readSeq")).toList());
    }

    @Test
    void conversationListOrdersByActivityCountsUnreadAndMentionsAndLeavesOutFormerMemberships() {
        long first = direct();
        long group = groups.create(human, new CreateGroupRequest("list-group", "Project", List.of("2", "3")));
        long removed = groups.create(
                new ChatActor(2, UserType.HUMAN, null), new CreateGroupRequest("list-removed", "Gone", List.of("1")));
        var second = new ChatActor(2, UserType.HUMAN, null);
        queries.read(human, group, 999);
        messages.send(
                second,
                group,
                new SendMessageRequest(
                        "mention", Instant.now(), new MessageContent("markdown", "@one", List.of("1"), List.of())),
                false);
        messages.send(second, group, send("plain", "plain"), false);
        groups.remove(second, removed, 1, true);
        messages.send(human, first, send("latest", "latest"), false);
        var items = (List<?>) queries.list(human, null, null, null, 50).get("items");
        assertEquals(
                List.of("" + first, "" + group),
                items.stream().map(i -> ((Map<?, ?>) i).get("id")).toList());
        var groupItem = (Map<?, ?>) items.get(1);
        assertEquals(2L, ((Number) groupItem.get("unread")).longValue());
        assertEquals(true, groupItem.get("hasUnreadMention"));
        assertEquals("Project", groupItem.get("name"));
        assertEquals(3L, ((Number) groupItem.get("memberCount")).longValue());
        assertEquals(0L, ((Number) ((Map<?, ?>) items.get(0)).get("unread")).longValue());
        assertNull(((Map<?, ?>) items.get(0)).get("hasUnreadMention"));
        assertEquals("latest", ((Map<?, ?>) ((Map<?, ?>) items.get(0)).get("lastMessage")).get("preview"));
        // The removed member learned that the conversation left their list.
        var left = inbox.pushed(1, "conversationUpdated").stream()
                .filter(e -> e.get("conversationId").equals("" + removed))
                .toList()
                .getLast();
        assertTrue(left.containsKey("conversation"));
        assertNull(left.get("conversation"));
        queries.read(human, group, 999);
        var read =
                (Map<?, ?>) ((List<?>) queries.list(human, null, null, null, 50).get("items")).get(1);
        assertEquals(0L, ((Number) read.get("unread")).longValue());
        assertNull(read.get("hasUnreadMention"));
    }

    @Test
    void conversationSummariesCarryKindStatusAndAnEmptyRecalledPreview() {
        long c = direct();
        var item =
                (Map<?, ?>) ((List<?>) queries.list(human, null, null, null, 50).get("items")).get(0);
        var last = (Map<?, ?>) item.get("lastMessage");
        assertEquals("friendAdded", last.get("preview"));
        assertEquals("system", last.get("kind"));
        assertEquals("normal", last.get("status"));
        assertNull(last.get("senderId"));
        messages.send(human, c, send("text-preview", "hello there"), false);
        item = (Map<?, ?>) ((List<?>) queries.list(human, null, null, null, 50).get("items")).get(0);
        last = (Map<?, ?>) item.get("lastMessage");
        assertEquals("hello there", last.get("preview"));
        assertEquals("user", last.get("kind"));
        assertEquals("normal", last.get("status"));
        assertEquals("1", last.get("senderId"));
        var recalled = messages.send(human, c, send("recalled-preview", "soon gone"), false);
        messages.recall(human, c, recalled.messageId());
        item = (Map<?, ?>) ((List<?>) queries.list(human, null, null, null, 50).get("items")).get(0);
        last = (Map<?, ?>) item.get("lastMessage");
        assertEquals("", last.get("preview"));
        assertEquals("user", last.get("kind"));
        assertEquals("recalled", last.get("status"));
    }

    @Test
    void attachmentBytesCannotBeForgedOrOverwrittenAndEachUploadIsItsOwnObject() throws Exception {
        long c = direct();
        byte[] bytes = "file content".getBytes();
        var first = upload(c, "file.txt", bytes);
        var firstMessage = messages.send(
                human,
                c,
                new SendMessageRequest(
                        "file1", Instant.now(), new MessageContent("markdown", "", List.of(), List.of(first))),
                false);
        var second = upload(c, "renamed.html", bytes);
        var secondMessage = messages.send(
                human,
                c,
                new SendMessageRequest(
                        "file2", Instant.now(), new MessageContent("markdown", "", List.of(), List.of(second))),
                false);
        // Identical content uploaded twice is two objects; each goes with its own message (05 4.2).
        assertEquals(2, objects.files.size());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM message_attachment", Integer.class));
        messages.recall(human, c, firstMessage.messageId());
        attachments.clean();
        assertEquals(1, objects.files.size());
        assertEquals(
                "renamed.html",
                attachments.references(c, secondMessage.messageId()).getFirst().get("name"));
        jdbc.update(
                "UPDATE message_attachment SET expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE message_id=?",
                secondMessage.messageId());
        attachments.clean();
        assertTrue(objects.files.isEmpty());
        assertEquals(
                "expired",
                attachments.references(c, secondMessage.messageId()).getFirst().get("status"));
        var intent = attachments.create(
                human, new AttachmentService.Request("" + c, "forged", "bad", "text/plain", 3, digest("abc")));
        var uri = URI.create(intent.get("uploadUrl").toString());
        String cap = uri.getQuery().substring("capability=".length());
        assertCode("INVALID_ARGUMENT", () -> {
            try {
                attachments.upload(
                        c,
                        id(intent.get("attachmentId").toString()),
                        cap,
                        "text/plain",
                        AttachmentService.disposition("bad"),
                        new ByteArrayInputStream("xyz".getBytes()));
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        assertTrue(objects.files.isEmpty());
    }

    String upload(long conversation, String name, byte[] bytes) throws Exception {
        String sha =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var intent = attachments.create(
                human,
                new AttachmentService.Request(
                        "" + conversation, UUID.randomUUID().toString(), name, "text/plain", bytes.length, sha));
        String id = intent.get("attachmentId").toString();
        String cap = URI.create(intent.get("uploadUrl").toString()).getQuery().substring("capability=".length());
        attachments.upload(
                conversation,
                ChatValues.id(id),
                cap,
                "text/plain",
                AttachmentService.disposition(name),
                new ByteArrayInputStream(bytes));
        assertCode("ATTACHMENT_UNAVAILABLE", () -> {
            try {
                attachments.upload(
                        conversation,
                        ChatValues.id(id),
                        cap,
                        "text/plain",
                        AttachmentService.disposition(name),
                        new ByteArrayInputStream(bytes));
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        return id;
    }

    @Test
    void uploadsAreRateLimitedAndDissolutionRejectsPreviouslyIssuedCapabilities() throws Exception {
        ChatTestSupport.inject(attachments, "rate", new InMemoryRateLimitStore());
        ChatTestSupport.inject(attachments, "uploadLimit", 2);
        long c = groups.create(human, new CreateGroupRequest("upload-close", "Upload", List.of("2")));
        var request = new AttachmentService.Request("" + c, "first", "test.txt", "text/plain", 3, digest("abc"));
        var first = attachments.create(human, request);
        var second = attachments.create(human, request);
        assertEquals(first.get("expiresAt"), second.get("expiresAt"));
        assertCode(
                "RATE_LIMITED",
                () -> attachments.create(
                        human,
                        new AttachmentService.Request("" + c, "third", "test.txt", "text/plain", 3, digest("abc"))));
        groups.dissolve(human, c);
        String cap = URI.create(second.get("uploadUrl").toString()).getQuery().substring("capability=".length());
        assertCode("FORBIDDEN", () -> {
            try {
                attachments.upload(
                        c,
                        id(second.get("attachmentId").toString()),
                        cap,
                        "text/plain",
                        AttachmentService.disposition("test.txt"),
                        new ByteArrayInputStream("abc".getBytes()));
            } catch (IOException failure) {
                throw new RuntimeException(failure);
            }
        });
        assertTrue(objects.files.isEmpty());
    }

    @Test
    void committedMessageReachesHumanMembersAndTheSenderEventCarriesItsRequestId() {
        long c = groups.create(human, new CreateGroupRequest("deliver", "Deliver", List.of("2", "3")));
        inbox.clear();
        turns.effects.clear();
        var sent = messages.send(human, c, toAgent("deliver-request", "hello members"), false);
        var own = inbox.pushed(1, "messageCreated").getFirst();
        assertEquals("deliver-request", own.get("clientRequestId"));
        assertEquals("" + sent.messageId(), own.get("messageId"));
        var received = inbox.pushed(2, "messageCreated").getFirst();
        assertNull(received.get("clientRequestId"));
        assertEquals("hello members", ((Map<?, ?>) ((Map<?, ?>) received.get("message")).get("content")).get("text"));
        assertTrue(push.frames.stream().anyMatch(f -> f.get("type").equals("inboxEvent")));
        // Agents read conversations through their turns, not through a change stream.
        assertNull(inbox.streams.get(3L));
        assertEquals(
                List.of("fanout:" + sent.messageId()),
                turns.effects.stream().filter(e -> e.startsWith("fanout:")).toList());
        assertEquals(
                1,
                jdbc.queryForObject(
                        "SELECT fanout_state FROM message WHERE conversation_id=? AND id=?",
                        Integer.class,
                        c,
                        sent.messageId()));
        assertEquals(
                "upsert",
                jdbc.queryForObject(
                        "SELECT operation FROM message_index_task WHERE message_id=?", String.class, sent.messageId()));
        assertEquals(sent.seq(), db.member(c, 1).getReadSeq());
        assertTrue(db.member(c, 2).getReadSeq() < sent.seq(), "Only the sender's read position advances");
        turns.effects.clear();
        messages.send(human, c, send("mentions-nobody", "no Agent is asked"), false);
        assertTrue(turns.effects.isEmpty(), "A group message that mentions no Agent opens no turn work");
        long people = groups.create(human, new CreateGroupRequest("people", "People", List.of("2")));
        turns.effects.clear();
        messages.send(human, people, send("people-only", "no Agent here"), false);
        assertTrue(turns.effects.isEmpty(), "A conversation without Agents creates no turns");
    }

    @Test
    void recallReachesTheMembersWithoutContentExceptThoseWhoDeletedItAndRollbackSendsNothing() {
        long c = groups.create(human, new CreateGroupRequest("recall-events", "Recall", List.of("2", "5")));
        var message = messages.send(human, c, send("recall-me", "sensitive body"), false);
        messages.delete(new ChatActor(5, UserType.HUMAN, null), c, message.messageId());
        assertEquals(
                List.of("" + message.messageId()),
                inbox.of(5, "messageRemoved").stream()
                        .map(e -> e.get("messageId"))
                        .toList());
        assertTrue(inbox.of(1, "messageRemoved").isEmpty(), "Deleting for oneself tells no one else");
        inbox.clear();
        turns.fail = true;
        assertThrows(IllegalStateException.class, () -> messages.recall(human, c, message.messageId()));
        assertTrue(inbox.streams.isEmpty(), "A rolled back recall sends nothing");
        turns.fail = false;
        messages.recall(human, c, message.messageId());
        for (long user : List.of(1L, 2L)) {
            var updated =
                    (Map<?, ?>) inbox.pushed(user, "messageUpdated").getFirst().get("message");
            assertEquals("recalled", updated.get("status"));
            assertFalse(updated.containsKey("content"));
        }
        assertTrue(inbox.pushed(5, "messageUpdated").isEmpty());
        assertFalse(db.json.writeValueAsString(inbox.pushed).contains("sensitive body"));
        assertEquals(
                1,
                jdbc.queryForObject(
                        "SELECT fanout_state FROM message WHERE conversation_id=? AND id=?",
                        Integer.class,
                        c,
                        message.messageId()));
    }

    @Test
    void quotingMessagesAreBuiltForEachReceiver() {
        long c = groups.create(human, new CreateGroupRequest("quote-events", "Quotes", List.of("2", "5")));
        var original = messages.send(human, c, send("quoted", "quoted body"), false);
        messages.delete(new ChatActor(2, UserType.HUMAN, null), c, original.messageId());
        inbox.clear();
        messages.send(
                human,
                c,
                new SendMessageRequest(
                        "quoting",
                        Instant.now(),
                        new MessageContent("markdown", "reply", List.of(), List.of(), "" + original.messageId())),
                false);
        Function<Long, Map<?, ?>> quote = user -> (Map<?, ?>)
                ((Map<?, ?>) inbox.pushed(user, "messageCreated").getFirst().get("message")).get("quote");
        assertEquals(true, quote.apply(1L).get("available"));
        assertEquals("quoted body", quote.apply(5L).get("text"));
        assertEquals(Map.of("messageId", "" + original.messageId(), "available", false), quote.apply(2L));
    }

    @Test
    void aRecallUpdatesTheQuotingMessagesForThoseWhoStillSeeThem() {
        long c = groups.create(human, new CreateGroupRequest("recall-quotes", "Quotes", List.of("2", "5")));
        var original = messages.send(human, c, send("recalled-source", "source body"), false);
        var quoting = new ArrayList<Long>();
        for (int i = 0; i < 2; i++) {
            var content = new MessageContent("markdown", "reply " + i, List.of(), List.of(), "" + original.messageId());
            quoting.add(messages.send(
                            human, c, new SendMessageRequest("recall-quoting-" + i, Instant.now(), content), false)
                    .messageId());
        }
        messages.delete(new ChatActor(2, UserType.HUMAN, null), c, quoting.getFirst());
        inbox.clear();
        messages.recall(human, c, original.messageId());
        Function<Long, List<String>> updated = user -> inbox.pushed(user, "messageUpdated").stream()
                .map(event -> event.get("messageId").toString())
                .toList();
        var all = List.of("" + original.messageId(), "" + quoting.get(0), "" + quoting.get(1));
        assertEquals(all, updated.apply(1L));
        assertEquals(all, updated.apply(5L));
        assertEquals(List.of("" + original.messageId(), "" + quoting.get(1)), updated.apply(2L));
        var reply = (Map<?, ?>) inbox.pushed(5, "messageUpdated").getLast().get("message");
        assertEquals(Map.of("messageId", "" + original.messageId(), "available", false), reply.get("quote"));
        assertEquals(
                "recalled",
                ((Map<?, ?>) inbox.pushed(5, "messageUpdated").getFirst().get("message")).get("status"));
    }

    /** A message service on connections that record every statement they prepare into {@code sql}. */
    MessageService recordedService(List<String> sql, Inbox streams) {
        var recording = new DelegatingDataSource(source) {
            @Override
            public Connection getConnection() throws SQLException {
                return new DelegatingConnection(super.getConnection()) {
                    @Override
                    public PreparedStatement prepareStatement(String statement) throws SQLException {
                        sql.add(statement.replaceAll("\\s+", " ").trim());
                        return super.prepareStatement(statement);
                    }
                };
            }
        };
        var recorded = new ChatTestDb(new JdbcTemplate(recording));
        var recordedDb = recorded.store(ids::incrementAndGet, db.json, new DataSourceTransactionManager(recording));
        var view = recorded.view(recordedDb, accounts, attachments, turns);
        var recordedFanout = recorded.fanout(recordedDb, view, streams, metrics);
        recorded.beans.addBean("fanout", recordedFanout);
        recorded.beans.addBean("notifications", recorded.notifications(recordedFanout, streams));
        recorded.beans.addBean("turns", turns);
        // Numbers come from outside the recorded statements, as Valkey hands them out.
        return recorded.messageService(
                recordedDb,
                accounts,
                attachments,
                recorded.mutations(recordedDb, accounts, turns),
                new MemorySequences(mappers.sequenceMapper));
    }

    /**
     * The index of the send's last write: its insert and the related rows after it, or the one request of a send that
     * only quotes; delivery begins next.
     */
    static int committed(List<String> sql) {
        int committed = -1;
        for (int i = 0; i < sql.size(); i++) {
            if (sql.get(i).startsWith("INSERT INTO message(") || sql.get(i).startsWith("START TRANSACTION;")) {
                committed = i;
                break;
            }
        }
        assertTrue(committed >= 0, String.join("\n", sql));
        while (committed + 1 < sql.size()
                && List.of(
                                "INSERT INTO message_quote",
                                "INSERT INTO message_forward_entry",
                                "UPDATE message SET content")
                        .stream()
                        .anyMatch(sql.get(committed + 1)::startsWith)) {
            committed++;
        }
        return committed;
    }

    /** The send reads the visible members with its insert, so its delivery reads nothing before the script. */
    @Test
    void aFirstDeliveryGetsTheVisibleMembersWithTheInsertAndReadsNothingBeforeItsChangeStreamScript() {
        long c = groups.create(human, new CreateGroupRequest("first-delivery", "First", List.of("2", "5")));
        var sql = new CopyOnWriteArrayList<String>();
        var appendedAt = new CopyOnWriteArrayList<Integer>();
        var streams = new ChatTestSupport.MemoryInbox(push) {
            @Override
            public synchronized void append(List<Event> events) {
                appendedAt.add(sql.size());
                super.append(events);
            }
        };
        var service = recordedService(sql, streams);
        service.send(human, c, send("plain-first", "plain text"), false);
        int committed = committed(sql);
        var beforeScript = sql.subList(committed + 1, appendedAt.getFirst());
        assertEquals(List.of(), beforeScript);
        assertTrue(sql.get(committed).contains("LEFT JOIN conversation_member cm"), sql.get(committed));
        assertTrue(
                sql.subList(0, committed).stream().noneMatch(q -> q.contains("message_attachment")),
                "A message without attachments does not read the attachment table");
        assertEquals(
                2,
                streams.pushed(2, "messageCreated").size()
                        + streams.pushed(5, "messageCreated").size());
    }

    SendMessageRequest quoting(String request, long... sources) {
        var ids = java.util.Arrays.stream(sources).mapToObj(Long::toString).toList();
        return new SendMessageRequest(
                request, Instant.now(), new MessageContent("markdown", "reply", List.of(), List.of(), null, null, ids));
    }

    void addHuman(long conversation, long user, long visibleFromSeq) {
        jdbc.update(
                "INSERT INTO conversation_member(conversation_id,user_id,membership_id,visible_from_seq,joined_at,"
                        + "user_type) VALUES (?,?,?,?,UTC_TIMESTAMP(3),'human')",
                conversation,
                user,
                1_000_000 + user,
                visibleFromSeq);
    }

    @Test
    void aQuotingDeliveryRunsAsManyStatementsForThirtyMembersAsForThree() {
        long small = groups.create(human, new CreateGroupRequest("quote-small", "Small", List.of("2", "5")));
        long large = groups.create(human, new CreateGroupRequest("quote-large", "Large", List.of("2", "5")));
        for (long user = 100; user < 127; user++) {
            addHuman(large, user, 1);
        }
        var sql = new CopyOnWriteArrayList<String>();
        var streams = new ChatTestSupport.MemoryInbox(push);
        var service = recordedService(sql, streams);
        var delivered = new ArrayList<List<String>>();
        for (long c : List.of(small, large)) {
            var source = messages.send(human, c, send("source-" + c, "quoted body"), false);
            var deleted = messages.send(human, c, send("deleted-" + c, "deleted body"), false);
            messages.delete(new ChatActor(2, UserType.HUMAN, null), c, deleted.messageId());
            sql.clear();
            service.send(human, c, quoting("quoting-" + c, source.messageId(), deleted.messageId()), false);
            delivered.add(List.copyOf(sql.subList(committed(sql) + 1, sql.size())));
        }
        assertEquals(delivered.get(0).size(), delivered.get(1).size(), () -> String.join("\n", delivered.get(1)));
        assertEquals(30, streams.streams.size(), "Every person in the large group got the message");
        var quotes = (List<?>)
                ((Map<?, ?>) streams.pushed(110, "messageCreated").getFirst().get("message")).get("quotes");
        assertEquals(
                List.of(true, true),
                quotes.stream().map(q -> ((Map<?, ?>) q).get("available")).toList());
    }

    /**
     * A send that only quotes is one request whatever the number of sources: it checks every source with the insert,
     * writes the quote rows with one statement and reads the sources back, in a transaction it commits itself.
     */
    @Test
    void aSendChecksEveryQuoteSourceInItsInsertRequest() {
        long c = groups.create(human, new CreateGroupRequest("quote-send", "Quote send", List.of("2", "5")));
        var first = messages.send(human, c, send("quote-a", "first source"), false);
        var second = messages.send(human, c, send("quote-b", "second source"), false);
        var third = messages.send(human, c, send("quote-c", "third source"), false);
        var sql = new CopyOnWriteArrayList<String>();
        var service = recordedService(sql, new ChatTestSupport.MemoryInbox(push));
        sql.clear();
        service.send(human, c, quoting("quote-one", first.messageId()), false);
        int one = committed(sql) + 1;
        sql.clear();
        service.send(human, c, quoting("quote-three", first.messageId(), second.messageId(), third.messageId()), false);
        int three = committed(sql) + 1;
        assertEquals(one, three, () -> String.join("\n", sql));
        assertEquals(1, three, () -> String.join("\n", sql));
        var request = sql.getFirst();
        assertTrue(request.startsWith("START TRANSACTION;"), request);
        assertTrue(request.strip().endsWith("COMMIT"), request);
        assertTrue(request.contains("message_deletion"), request);
        assertEquals(1, request.split("INSERT INTO message_quote", -1).length - 1, request);
    }

    /**
     * The first delivery of a quoting message uses the send's sources and members and asks the database only for
     * deletions.
     */
    @Test
    void aQuotingFirstDeliveryReadsOnlyDeletionsBeforeItsScript() {
        long c = groups.create(human, new CreateGroupRequest("quote-fresh", "Fresh", List.of("2", "5")));
        var source = messages.send(human, c, send("quote-source", "quoted body"), false);
        var sql = new CopyOnWriteArrayList<String>();
        var appendedAt = new CopyOnWriteArrayList<Integer>();
        var streams = new ChatTestSupport.MemoryInbox(push) {
            @Override
            public synchronized void append(List<Event> events) {
                appendedAt.add(sql.size());
                super.append(events);
            }
        };
        var service = recordedService(sql, streams);
        service.send(human, c, quoting("quote-fresh", source.messageId()), false);
        var beforeScript = sql.subList(committed(sql) + 1, appendedAt.getFirst());
        assertEquals(1, beforeScript.size(), () -> String.join("\n", beforeScript));
        assertTrue(beforeScript.getFirst().contains("FROM message_deletion"), beforeScript.getFirst());
        var delivered =
                (Map<?, ?>) streams.pushed(2, "messageCreated").getFirst().get("message");
        assertEquals("quoted body", ((Map<?, ?>) delivered.get("quote")).get("text"));
    }

    @Test
    void aDeliveredQuoteIsAvailableExactlyWhereItsReceiverMayQuoteIt() {
        long c = groups.create(human, new CreateGroupRequest("quote-availability", "Availability", List.of("2", "5")));
        var deleted = messages.send(human, c, send("deleted-source", "deleted by 2"), false);
        messages.delete(new ChatActor(2, UserType.HUMAN, null), c, deleted.messageId());
        var expiring = messages.send(human, c, send("expiring-source", "expires later"), false);
        addHuman(c, 6, expiring.seq() + 1);
        inbox.clear();
        var reply = messages.send(human, c, quoting("quote-two", deleted.messageId(), expiring.messageId()), false);
        var receivers = List.of(1L, 2L, 5L, 6L);
        Function<Long, List<Object>> available = user -> ((List<?>) ((Map<?, ?>)
                                inbox.pushed(user, "messageCreated").getFirst().get("message"))
                        .get("quotes"))
                .stream().map(q -> (Object) ((Map<?, ?>) q).get("available")).toList();
        Function<Long, List<Object>> quotable = user -> {
            long from = db.member(c, user).getVisibleFromSeq();
            return List.of(deleted.messageId(), expiring.messageId()).stream()
                    .map(source -> (Object)
                            (mappers.messages.selectQuotable(c, source, from, db.messageCutoff(), user) != null))
                    .toList();
        };
        assertEquals(
                List.of(List.of(true, true), List.of(false, true), List.of(true, true), List.of(false, false)),
                receivers.stream().map(available).toList());
        assertEquals(
                receivers.stream().map(quotable).toList(),
                receivers.stream().map(available).toList());
        var message = (Map<?, ?>) inbox.pushed(1, "messageCreated").getFirst().get("message");
        assertEquals(
                Map.of(
                        "messageId",
                        "" + expiring.messageId(),
                        "available",
                        true,
                        "seq",
                        "" + expiring.seq(),
                        "senderId",
                        "1",
                        "text",
                        "expires later"),
                ((List<?>) message.get("quotes")).get(1));
        assertEquals(((List<?>) message.get("quotes")).getFirst(), message.get("quote"));
        jdbc.update(
                "UPDATE message SET sent_at = sent_at - INTERVAL 2 YEAR WHERE conversation_id=? AND id=?",
                c,
                expiring.messageId());
        inbox.clear();
        fanout.deliver(c, reply.messageId());
        assertEquals(
                List.of(List.of(true, false), List.of(false, false), List.of(true, false), List.of(false, false)),
                receivers.stream().map(available).toList());
        assertEquals(
                receivers.stream().map(quotable).toList(),
                receivers.stream().map(available).toList());
    }

    @Test
    void aRepeatedDeliveryReadsReactionsAddedWhileTheFirstOneFailed() {
        long c = groups.create(human, new CreateGroupRequest("repeat-reactions", "Repeat", List.of("2")));
        inbox.clear();
        inbox.fail = true;
        var sent = messages.send(human, c, send("repeat", "react before delivery"), false);
        inbox.fail = false;
        jdbc.update(
                "INSERT INTO message_reaction(conversation_id,message_id,user_id,emoji) VALUES (?,?,2,'👍')",
                c,
                sent.messageId());
        fanout.scan();
        var message = (Map<?, ?>) inbox.pushed(1, "messageCreated").getFirst().get("message");
        var reaction = (Map<?, ?>) ((List<?>) message.get("reactions")).getFirst();
        assertEquals("👍", reaction.get("emoji"));
        assertEquals(List.of("2"), reaction.get("userIds"));
    }

    @Test
    void reactionsReachEveryReceiverWithTheirOwnMineFlag() {
        long c = groups.create(human, new CreateGroupRequest("reaction-events", "Reactions", List.of("2")));
        var message = messages.send(human, c, send("react", "react to me"), false);
        inbox.clear();
        mappers.reactions(db, accounts, queries, notifications).set(human, c, message.messageId(), "👍", true);
        Function<Long, Object> mine = user -> ((Map<?, ?>) ((List<?>) ((Map<?, ?>) inbox.pushed(user, "messageUpdated")
                                        .getFirst()
                                        .get("message"))
                                .get("reactions"))
                        .getFirst())
                .get("mine");
        assertEquals(true, mine.apply(1L));
        assertEquals(false, mine.apply(2L));
    }

    @Test
    void interruptedDeliveryKeepsItsStateAndTheScanFinishesItOnce() {
        long failing = groups.create(human, new CreateGroupRequest("scan-a", "Scan", List.of("2", "3")));
        long healthy = groups.create(human, new CreateGroupRequest("scan-b", "Scan", List.of("2")));
        inbox.clear();
        inbox.fail = true;
        var lost = messages.send(human, failing, toAgent("lost", "lost push"), false);
        assertEquals(1, metrics.counter("chat.fanout.failures").count());
        inbox.fail = false;
        String state = "SELECT fanout_state FROM message WHERE conversation_id=? AND id=?";
        assertEquals(0, jdbc.queryForObject(state, Integer.class, failing, lost.messageId()));
        assertTrue(inbox.streams.isEmpty());
        // A conversation whose turns cannot be created yet does not hold up the others.
        var poisoned = new ChatTestSupport.Turns() {
            @Override
            public void fanout(long c, MessageDO m, List<ConversationMemberDO> members) {
                if (c == failing) {
                    throw new IllegalStateException("Poison conversation");
                }
                super.fanout(c, m, members);
            }
        };
        mappers.beans.addBean("turns", poisoned);
        inbox.fail = true;
        var other = messages.send(human, healthy, send("other", "other push"), false);
        inbox.fail = false;
        fanout.scan();
        assertEquals(0, jdbc.queryForObject(state, Integer.class, failing, lost.messageId()));
        assertEquals(1, jdbc.queryForObject(state, Integer.class, healthy, other.messageId()));
        mappers.beans.addBean("turns", turns);
        fanout.scan();
        assertEquals(1, jdbc.queryForObject(state, Integer.class, failing, lost.messageId()));
        int events = inbox.of(2, "messageCreated").size();
        fanout.scan();
        assertEquals(events, inbox.of(2, "messageCreated").size(), "A finished delivery is not repeated");
        assertTrue(inbox.of(2, "messageCreated").stream()
                .anyMatch(e -> e.get("messageId").equals("" + lost.messageId())));
        assertEquals(
                1,
                turns.effects.stream()
                        .filter(e -> e.equals("fanout:" + lost.messageId()))
                        .count());
    }

    @Test
    void conversationEventsOfAWriteAreAppendedOnlyAfterItsCommit() {
        long c = groups.create(human, new CreateGroupRequest("after-commit", "After", List.of("2")));
        inbox.clear();
        long seq = mappers.sequences.next(c);
        db.transactions().execute(status -> {
            db.system(c, seq, "test", Map.of());
            assertTrue(inbox.streams.isEmpty(), "Nothing is visible before the commit");
            return null;
        });
        // The notice reaches the members as one new message; their lists take it as the newest from that event.
        var created = inbox.pushed(2, "messageCreated");
        assertEquals(1, created.size());
        assertEquals(Long.toString(seq), ((Map<?, ?>) created.getFirst().get("message")).get("seq"));
        assertEquals(1, inbox.of(2, "messageCreated").size());
        inbox.clear();
        long rolledBack = mappers.sequences.next(c);
        assertThrows(
                IllegalStateException.class,
                () -> db.transactions().execute(status -> {
                    db.system(c, rolledBack, "test", Map.of());
                    throw new IllegalStateException("rolled back");
                }));
        assertTrue(inbox.streams.isEmpty(), "A rolled back write sends nothing");
    }

    @Test
    void synchronizationReadsWhatEventsReferToAsItIsNowAndKeepsEventsWhoseSubjectIsGone() {
        long c = groups.create(human, new CreateGroupRequest("sync", "Sync", List.of("2", "3")));
        var second = new ChatActor(2, UserType.HUMAN, null);
        long start = notifications.inboxSeq(2);
        var kept = messages.send(human, c, send("sync-kept", "kept body"), false);
        var gone = messages.send(human, c, send("sync-gone", "gone body"), false);
        messages.recall(human, c, kept.messageId());
        messages.delete(second, c, gone.messageId());
        var state = map("turnId", "77", "state", "queued");
        notifications.turn(2, c, state);
        groups.rename(human, c, "Renamed");
        var page = notifications.sync(2, start, 200, Integer.MAX_VALUE);
        assertEquals(Long.toString(notifications.inboxSeq(2)), page.get("inboxSeq"));
        assertEquals(false, page.get("hasMore"));
        assertEquals(false, page.get("resetRequired"));
        var events = (List<?>) page.get("events");
        assertEquals(notifications.inboxSeq(2) - start, events.size(), "Event numbers stay consecutive");
        for (int i = 0; i < events.size(); i++) {
            assertEquals(Long.toString(start + i + 1), ((Map<?, ?>) events.get(i)).get("inboxSeq"));
        }
        Function<String, List<Map<?, ?>>> of = kind -> events.stream()
                .<Map<?, ?>>map(e -> (Map<?, ?>) e)
                .filter(e -> e.get("kind").equals(kind))
                .toList();
        // The recalled message is read as it is now, and the deleted one keeps only its reference.
        var created = of.apply("messageCreated");
        var keptEvent = created.stream()
                .filter(e -> e.get("messageId").equals("" + kept.messageId()))
                .findFirst()
                .orElseThrow();
        assertEquals("recalled", ((Map<?, ?>) keptEvent.get("message")).get("status"));
        var goneEvent = created.stream()
                .filter(e -> e.get("messageId").equals("" + gone.messageId()))
                .findFirst()
                .orElseThrow();
        assertFalse(goneEvent.containsKey("message"));
        assertEquals(
                "" + gone.messageId(), of.apply("messageRemoved").getFirst().get("messageId"));
        assertFalse(db.json.writeValueAsString(page).contains("gone body"));
        assertEquals(
                "Renamed",
                ((Map<?, ?>) of.apply("conversationUpdated").getLast().get("conversation")).get("name"));
        assertEquals("77", ((Map<?, ?>) of.apply("turnUpdated").getFirst()).get("turnId"));
        // The turn's stored state is read back through delivery, which the test bridge answers with nothing.
        assertFalse(of.apply("turnUpdated").getFirst().containsKey("turn"));
        groups.remove(human, c, 2, true);
        var after =
                (List<?>) notifications.sync(2, start, 200, Integer.MAX_VALUE).get("events");
        // The removed member is not told of the removal message, only that the conversation left their list.
        assertEquals(events.size() + 1, after.size(), "Events of a conversation the user left are kept");
        var left = (Map<?, ?>) after.getLast();
        assertEquals("conversationUpdated", left.get("kind"));
        assertTrue(left.containsKey("conversation"));
        assertNull(left.get("conversation"));
        assertEquals("" + kept.messageId(), ((Map<?, ?>) after.getFirst()).get("messageId"));
        assertFalse(((Map<?, ?>) after.getFirst()).containsKey("message"), "A former member sees references only");
    }

    @Test
    void synchronizationPagesStopAtTheFrameBudgetAndBeyondTheStreamAskForAReset() {
        long c = groups.create(human, new CreateGroupRequest("sync-pages", "Pages", List.of("2")));
        long start = notifications.inboxSeq(2);
        for (int i = 0; i < 5; i++) {
            messages.send(human, c, send("page-" + i, "x".repeat(2000)), false);
        }
        var full = notifications.sync(2, start, 200, Integer.MAX_VALUE);
        assertEquals(5, ((List<?>) full.get("events")).size());
        int one = inbox.size((Map<String, Object>) ((List<?>) full.get("events")).getFirst());
        var limited = notifications.sync(2, start, 200, one * 2 + one / 2);
        assertEquals(2, ((List<?>) limited.get("events")).size());
        assertEquals(true, limited.get("hasMore"));
        var counted = notifications.sync(2, start, 3, Integer.MAX_VALUE);
        assertEquals(3, ((List<?>) counted.get("events")).size());
        assertEquals(true, counted.get("hasMore"));
        // A single event larger than the budget still makes progress.
        assertEquals(1, ((List<?>) notifications.sync(2, start, 200, 1).get("events")).size());
        long current = notifications.inboxSeq(2);
        var ahead = notifications.sync(2, current + 1, 200, Integer.MAX_VALUE);
        assertEquals(true, ahead.get("resetRequired"));
        assertEquals(Long.toString(current), ahead.get("inboxSeq"));
        var latest = notifications.sync(2, current, 200, Integer.MAX_VALUE);
        assertEquals(List.of(), latest.get("events"));
        assertEquals(false, latest.get("resetRequired"));
    }

    @Test
    void sendingTheSameRequestAgainAnswersItsReceiptAndAChangedBodyConflicts() {
        long c = groups.create(human, new CreateGroupRequest("idempotent", "Idempotent", List.of("2")));
        var request = send("once", "only once");
        var first = messages.send(human, c, request, false);
        var again = messages.send(human, c, request, false);
        assertEquals(first.messageId(), again.messageId());
        assertEquals(first.seq(), again.seq());
        assertEquals(
                1,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM message WHERE conversation_id=? AND client_request_id='once'",
                        Integer.class,
                        c));
        assertEquals(
                1,
                inbox.of(2, "messageCreated").stream()
                        .filter(e -> e.get("messageId").equals("" + first.messageId()))
                        .count());
        assertCode(
                "IDEMPOTENCY_CONFLICT",
                () -> messages.send(
                        human,
                        c,
                        new SendMessageRequest(
                                "once",
                                request.requestCreatedAt(),
                                send("x", "changed").content()),
                        false));
        assertEquals(first.seq(), jdbc.queryForObject("SELECT last_seq FROM conversation WHERE id=?", Long.class, c));
    }

    @Test
    void conversationListPageCostsTheSameNumberOfQueriesForAnyNumberOfConversations() {
        var statements = new AtomicInteger();
        var counting = new StatementCount(source, statements);
        var countingMappers = sharing(counting);
        var countingDb =
                countingMappers.store(ids::incrementAndGet, db.json, new DataSourceTransactionManager(counting));
        var view = countingMappers.view(countingDb, accounts, attachments, turns);
        var listing = countingMappers.queries(
                countingDb,
                accounts,
                attachments,
                turns,
                view,
                countingMappers.summaries(countingDb),
                countingMappers.history(countingDb, view));
        IntSupplier page = () -> {
            statements.set(0);
            listing.list(human, null, null, null, 50);
            return statements.get();
        };
        for (int i = 0; i < 3; i++) {
            long g = groups.create(human, new CreateGroupRequest("few-" + i, "Few " + i, List.of("2")));
            messages.send(human, g, send("few-" + i, "hello " + i), false);
        }
        direct();
        int few = page.getAsInt();
        for (int i = 0; i < 30; i++) {
            long g = groups.create(human, new CreateGroupRequest("many-" + i, "Many " + i, List.of("2")));
            messages.send(human, g, send("many-" + i, "hello " + i), false);
        }
        assertEquals(few, page.getAsInt());
        assertTrue(few <= 6, "One page reads the list, last messages, deletions, groups and counts: " + few);
    }

    @Test
    void conversationListPagesByActivityWithItsCursor() {
        var created = new ArrayList<Long>();
        for (int i = 0; i < 7; i++) {
            long g = groups.create(human, new CreateGroupRequest("cursor-" + i, "Cursor " + i, List.of("2")));
            created.add(g);
        }
        // Equal activity times fall back to the conversation ID.
        jdbc.update("UPDATE conversation SET updated_at='2026-01-01 00:00:00.000' WHERE kind='group'");
        jdbc.update("UPDATE conversation SET updated_at='2026-01-02 00:00:00.000' WHERE id=?", created.get(2));
        var order = new ArrayList<String>();
        String cursor = null;
        do {
            var listed = queries.list(human, null, cursor, null, 3);
            ((List<?>) listed.get("items"))
                    .forEach(i -> order.add(((Map<?, ?>) i).get("id").toString()));
            cursor = (String) listed.get("nextCursor");
        } while (cursor != null);
        var expected = new ArrayList<String>();
        expected.add("" + created.get(2));
        created.stream()
                .filter(id -> id != created.get(2).longValue())
                .sorted(java.util.Comparator.reverseOrder())
                .forEach(id -> expected.add("" + id));
        assertEquals(expected, order);
        assertCode(
                "INVALID_ARGUMENT",
                () -> queries.list(
                        new ChatActor(2, UserType.HUMAN, null),
                        null,
                        (String) queries.list(human, null, null, null, 3).get("nextCursor"),
                        null,
                        3));
    }

    static final class StatementCount extends DelegatingDataSource {
        final AtomicInteger count;

        StatementCount(DataSource source, AtomicInteger count) {
            super(source);
            this.count = count;
        }

        @Override
        public Connection getConnection() throws SQLException {
            return new DelegatingConnection(super.getConnection()) {
                @Override
                public PreparedStatement prepareStatement(String sql) throws SQLException {
                    count.incrementAndGet();
                    return super.prepareStatement(sql);
                }
            };
        }
    }

    @Test
    void historyRangesAreAscendingRegardlessOfTraversalAndRejoinStartsANewView() {
        long c = groups.create(human, new CreateGroupRequest("ranges", "Ranges", List.of("2", "3")));
        messages.send(human, c, send("first", "first"), false);
        messages.send(human, c, send("second", "second"), false);
        var descending = queries.history(human, c, null, null, null, 2);
        assertEquals(map("fromSeq", "2", "toSeq", "3"), descending.get("range"));
        assertEquals("2", descending.get("nextCursor"));
        assertTrue(((List<?>) queries.history(human, c, null, Long.MAX_VALUE, null, 50)
                        .get("items"))
                .isEmpty());
        long oldMembership = db.member(c, 2).getMembershipId();
        groups.remove(human, c, 2, true);
        groups.invite(human, c, List.of("2"));
        var rejoined = db.member(c, 2);
        assertNotEquals(oldMembership, rejoined.getMembershipId());
        assertTrue(rejoined.getVisibleFromSeq() > 3, "A rejoined member does not see the old history");
        assertCode("NOT_FOUND", () -> groups.invite(human, 999999, List.of("2")));
    }

    @Test
    void fiftyAndHundredItemHistoryPagesCoverTheSameVisibleWindow() {
        long c = direct();
        long first = mappers.sequences.reserve(c, 125);
        db.transactions().execute(status -> {
            for (int i = 0; i < 125; i++) {
                db.system(c, first + i, "test", Map.of("index", i));
            }
            return null;
        });
        var removed =
                jdbc.queryForList("SELECT id FROM message WHERE conversation_id=? AND MOD(seq,4)=0", Long.class, c);
        for (long message : removed) {
            messages.delete(human, c, message);
        }
        assertEquals(historyIds(c, 50), historyIds(c, 100));
        assertEquals(95, historyIds(c, 50).size());
    }

    List<String> historyIds(long conversation, int limit) {
        var ids = new ArrayList<String>();
        long after = 0;
        while (true) {
            var page = queries.history(human, conversation, null, after, null, limit);
            for (var row : (List<?>) page.get("items")) {
                ids.add(((Map<?, ?>) row).get("id").toString());
            }
            if (!Boolean.TRUE.equals(page.get("hasMore"))) {
                return ids;
            }
            long next =
                    Long.parseLong(((Map<?, ?>) page.get("range")).get("toSeq").toString());
            assertTrue(next > after);
            after = next;
        }
    }

    @Test
    void conversationListPagesThroughThousandsOfMembershipsWithoutRepeats() {
        var batch = new ArrayList<Object[]>();
        for (long c = 50000; c < 52505; c++) {
            batch.add(new Object[] {c});
        }
        // Each row is the system conversation of another user; only the membership matters for the list.
        jdbc.batchUpdate(
                "INSERT INTO conversation(id,kind,first_user_id,second_user_id,created_at,updated_at) "
                        + "VALUES (?,'system',?,0,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                batch.stream().map(row -> new Object[] {row[0], row[0]}).toList());
        jdbc.batchUpdate(
                "INSERT INTO conversation_member(conversation_id,user_id,membership_id,user_type,joined_at) "
                        + "VALUES (?,1,1,'human',UTC_TIMESTAMP(3))",
                batch);
        var seen = new HashSet<String>();
        String cursor = null;
        do {
            var page = queries.list(human, null, cursor, null, 100);
            for (var item : (List<?>) page.get("items")) {
                assertTrue(seen.add(((Map<?, ?>) item).get("id").toString()));
            }
            cursor = (String) page.get("nextCursor");
        } while (cursor != null);
        assertEquals(2505, seen.size());
    }

    @Test
    void retentionPreservesConversationAndDeletesOnlyExpiredContent() {
        long c = direct();
        var message = messages.send(human, c, send("one", "expire"), false);
        jdbc.update("UPDATE message SET sent_at=UTC_TIMESTAMP(3)-INTERVAL 2 YEAR WHERE conversation_id=?", c);
        mappers.retention(db).clean();
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM message WHERE conversation_id=?", Long.class, c));
        assertEquals(3L, jdbc.queryForObject("SELECT expired_before_seq FROM conversation WHERE id=?", Long.class, c));
        assertEquals(
                "delete",
                jdbc.queryForObject(
                        "SELECT operation FROM message_index_task WHERE message_id=?",
                        String.class,
                        message.messageId()));
    }

    @Test
    void realSearchIndexesTextFiltersViewsAndRecoversAfterIndexLoss() {
        try (var elastic = IntegrationContainers.elasticsearch()) {
            var indexes = new SearchIndexes(elastic.client());
            Runnable refresh = () -> indexes.refresh(elastic.prefix() + "*");
            var index = new MessageSearchIndex(indexes, elastic.prefix() + "message-");
            var search = mappers.search(db, index, queries, accounts);
            long c = direct();
            var created = messages.send(human, c, send("search", "这个报错需要检查"), false);
            for (int i = 0; i < 4; i++) {
                search.synchronize();
            }
            refresh.run();
            assertEquals(
                    1,
                    ((List<?>) search.search(human, null, "报错", null, null, 20).get("items")).size());
            assertEquals(
                    0,
                    ((List<?>) search.search(new ChatActor(2, UserType.HUMAN, null), null, "报错", null, null, 20)
                                    .get("items"))
                            .size());
            messages.delete(human, c, created.messageId());
            assertEquals(
                    0,
                    ((List<?>) search.search(human, null, "报错", null, null, 20).get("items")).size());
            assertEquals(
                    1,
                    ((List<?>) search.search(agent, null, "报错", null, null, 20).get("items")).size());
            for (String name : index.indices()) {
                index.delete(name);
            }
            search.synchronize();
            assertEquals(
                    0,
                    ((List<?>) search.search(agent, null, "报错", null, null, 20).get("items")).size());
            for (int i = 0; i < 4; i++) {
                search.synchronize();
            }
            refresh.run();
            assertEquals(
                    1,
                    ((List<?>) search.search(agent, null, "报错", null, null, 20).get("items")).size());
            messages.recall(human, c, created.messageId());
            assertEquals(
                    0,
                    ((List<?>) search.search(agent, null, "报错", null, null, 20).get("items")).size());
            search.synchronize();
            index.write(
                    index.index(created.sentAt()),
                    c,
                    created.messageId(),
                    1,
                    created.sentAt(),
                    "这个报错需要检查",
                    false,
                    List.of("1", "3"));
            refresh.run();
            assertTrue(index.search("报错", 3, null, null, 20).isEmpty());
            String expiredIndex = index.index(
                    Instant.now().atZone(ZoneOffset.UTC).minusYears(2).toInstant());
            index.ensure(expiredIndex);
            search.synchronize();
            assertFalse(index.exists(expiredIndex));
            String currentIndex = index.index(Instant.now());
            assertTrue(index.exists(currentIndex));
        }
    }

    private long building() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM message_search_rebuild WHERE state='building'", Long.class);
    }

    private int found(MessageSearch search, String q) {
        return ((List<?>) search.search(human, null, q, null, null, 20).get("items")).size();
    }

    private String taskState(long message) {
        return jdbc.queryForObject("SELECT state FROM message_index_task WHERE message_id=?", String.class, message);
    }

    private void synchronizeUntilReady(MessageSearch search) {
        for (int i = 0; i < 20 && (i == 0 || building() > 0 || mappers.indexTasks.countPending() > 0); i++) {
            search.synchronize();
        }
        assertEquals(0L, building());
        assertEquals(0L, mappers.indexTasks.countPending());
    }

    @Test
    void indexedMonthsStayReadyInANewProcessWithoutWritingIndexTasks() {
        try (var elastic = IntegrationContainers.elasticsearch()) {
            var indexes = new SearchIndexes(elastic.client());
            var index = new MessageSearchIndex(indexes, elastic.prefix() + "message-");
            long c = direct();
            messages.send(human, c, send("ready-1", "就绪的索引"), false);
            synchronizeUntilReady(mappers.search(db, index, queries, accounts));
            assertEquals(
                    0L,
                    jdbc.queryForObject("SELECT COUNT(*) FROM message_search_rebuild", Long.class),
                    "the index of a new month is created without a rebuild");
            String tasksQuery = "SELECT message_id, version, state, attempts, next_attempt_at FROM message_index_task "
                    + "ORDER BY message_id";
            var before = jdbc.queryForList(tasksQuery);

            var next = mappers.search(db, index, queries, accounts);
            next.synchronize();
            assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM message_search_rebuild", Long.class));
            assertEquals(before, jdbc.queryForList(tasksQuery));
            indexes.refresh(elastic.prefix() + "*");
            assertEquals(1, found(next, "就绪"));
        }
    }

    @Test
    void anIndexLostAfterTheCheckFailsTheWriteAndTheNextCheckRebuildsIt() {
        try (var elastic = IntegrationContainers.elasticsearch()) {
            var indexes = new SearchIndexes(elastic.client());
            var lose = new AtomicBoolean();
            var index = new MessageSearchIndex(indexes, elastic.prefix() + "message-") {
                @Override
                public Map<String, State> states(List<String> names) {
                    var states = super.states(names);
                    if (lose.getAndSet(false)) {
                        names.forEach(indexes::deleteIndex);
                    }
                    return states;
                }
            };
            var search = mappers.search(db, index, queries, accounts);
            long c = direct();
            messages.send(human, c, send("lost-1", "丢失之前"), false);
            synchronizeUntilReady(search);
            var later = messages.send(human, c, send("lost-2", "丢失之后"), false);
            lose.set(true);
            search.synchronize();
            assertFalse(index.exists(index.index(later.sentAt())), "a failed write must not create the index");
            assertEquals("pending", taskState(later.messageId()));
            assertEquals(
                    1,
                    jdbc.queryForObject(
                            "SELECT attempts FROM message_index_task WHERE message_id=?",
                            Integer.class,
                            later.messageId()));

            search.synchronize();
            assertTrue(index.exists(index.index(later.sentAt())));
            assertEquals(1L, building());
            assertEquals(0, found(search, "丢失"), "search answers nothing while it rebuilds");
            synchronizeUntilReady(search);
            indexes.refresh(elastic.prefix() + "*");
            assertEquals(1, found(search, "丢失之前"));
            assertEquals(1, found(search, "丢失之后"));
        }
    }

    @Test
    void aWatermarkBehindTheDatabaseQueuesOnlyTheTasksAfterItAgain() {
        try (var elastic = IntegrationContainers.elasticsearch()) {
            var indexes = new SearchIndexes(elastic.client());
            var index = new MessageSearchIndex(indexes, elastic.prefix() + "message-");
            long c = direct();
            var first = messages.send(human, c, send("lag-1", "落后的第一条"), false);
            var second = messages.send(human, c, send("lag-2", "落后的第二条"), false);
            var third = messages.send(human, c, send("lag-3", "落后的第三条"), false);
            synchronizeUntilReady(mappers.search(db, index, queries, accounts));
            // Hours apart, wider than the catch-up overlap.
            Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            long hour = 0;
            for (var sent : List.of(third, second, first)) {
                jdbc.update(
                        "UPDATE message_index_task SET next_attempt_at=? WHERE message_id=?",
                        Timestamp.from(now.minus(++hour, ChronoUnit.HOURS)),
                        sent.messageId());
            }
            // The index as backed up half an hour after the first write: the later two are not in it.
            String name = index.index(first.sentAt());
            for (var sent : List.of(second, third)) {
                indexes.deleteVersioned(name, c + "-" + sent.messageId(), 1);
            }
            var restored = now.minus(3, ChronoUnit.HOURS).plus(30, ChronoUnit.MINUTES);
            indexes.call(client -> client.index(i -> i.index(name)
                    .id("watermark")
                    .document(Map.of(
                            "watermark",
                            restored.toEpochMilli(),
                            "watermarkConversationId",
                            c,
                            "watermarkMessageId",
                            first.messageId(),
                            "watermarkVersion",
                            1))));

            var next = mappers.search(db, index, queries, accounts);
            next.rebuild();
            assertEquals("completed", taskState(first.messageId()));
            assertEquals("pending", taskState(second.messageId()));
            assertEquals("pending", taskState(third.messageId()));
            assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM message_search_rebuild", Long.class));
            synchronizeUntilReady(next);
            indexes.refresh(elastic.prefix() + "*");
            assertEquals(3, found(next, "落后的"));
            assertTrue(index.state(name).watermark().position().isAfter(restored));
        }
    }

    @Test
    void anIndexWithoutAWatermarkIsWrittenAgainForItsWholeMonth() {
        try (var elastic = IntegrationContainers.elasticsearch()) {
            var indexes = new SearchIndexes(elastic.client());
            var index = new MessageSearchIndex(indexes, elastic.prefix() + "message-");
            long c = direct();
            var first = messages.send(human, c, send("old-1", "老索引的第一条"), false);
            var second = messages.send(human, c, send("old-2", "老索引的第二条"), false);
            synchronizeUntilReady(mappers.search(db, index, queries, accounts));
            // An index created before watermarks: no watermark document and no write alias.
            String name = index.index(first.sentAt());
            indexes.call(client -> client.delete(d -> d.index(name).id("watermark")));
            indexes.call(
                    client -> client.indices().deleteAlias(a -> a.index(name).name(name + "-writer")));
            indexes.deleteVersioned(name, c + "-" + second.messageId(), 1);

            var next = mappers.search(db, index, queries, accounts);
            next.rebuild();
            assertEquals("pending", taskState(first.messageId()));
            assertEquals("pending", taskState(second.messageId()));
            assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM message_search_rebuild", Long.class));
            synchronizeUntilReady(next);
            indexes.refresh(elastic.prefix() + "*");
            assertEquals(2, found(next, "老索引"));
            assertNotNull(index.state(name).watermark());
        }
    }

    @Test
    void aRebuildInProgressWritesToAnIndexFromBeforeWatermarks() {
        try (var elastic = IntegrationContainers.elasticsearch()) {
            var indexes = new SearchIndexes(elastic.client());
            var index = new MessageSearchIndex(indexes, elastic.prefix() + "message-");
            long c = direct();
            var sent = messages.send(human, c, send("upgrade-1", "升级时的重建"), false);
            synchronizeUntilReady(mappers.search(db, index, queries, accounts));
            String name = index.index(sent.sentAt());
            indexes.call(client -> client.delete(d -> d.index(name).id("watermark")));
            indexes.call(
                    client -> client.indices().deleteAlias(a -> a.index(name).name(name + "-writer")));
            indexes.deleteVersioned(name, c + "-" + sent.messageId(), 1);
            mappers.searchRebuilds.start("before-the-update");

            var next = mappers.search(db, index, queries, accounts);
            synchronizeUntilReady(next);
            indexes.refresh(elastic.prefix() + "*");
            assertEquals(1, found(next, "升级时的重建"));
        }
    }

    @Test
    void indicesNewerThanARestoredDatabaseAreRebuiltFromIt() {
        try (var elastic = IntegrationContainers.elasticsearch()) {
            var indexes = new SearchIndexes(elastic.client());
            var index = new MessageSearchIndex(indexes, elastic.prefix() + "message-");
            long c = direct();
            var kept = messages.send(human, c, send("restored-1", "恢复的数据库"), false);
            synchronizeUntilReady(mappers.search(db, index, queries, accounts));
            // The database as backed up before the indexed write was recorded.
            jdbc.update("DELETE FROM message_index_task");

            var next = mappers.search(db, index, queries, accounts);
            next.rebuild();
            assertEquals(1L, building());
            assertEquals(
                    MessageSearchIndex.Watermark.EMPTY,
                    index.state(index.index(kept.sentAt())).watermark());
            synchronizeUntilReady(next);
            indexes.refresh(elastic.prefix() + "*");
            assertEquals(1, found(next, "恢复的数据库"));
        }
    }

    @Test
    void searchRebuildStopsWhenTheContextClosesAndTheNextProcessResumesItsCursor() {
        // Answers as if every monthly index exists, so the rebuild needs no Elasticsearch.
        var index = new MessageSearchIndex(null, "duofolk-message-v1-") {
            @Override
            public Map<String, State> states(List<String> names) {
                var result = new java.util.LinkedHashMap<String, State>();
                names.forEach(name -> result.put(name, new State(true, Watermark.EMPTY)));
                return result;
            }

            @Override
            public boolean ensure(String name) {
                return false;
            }
        };
        long c = direct();
        var first = messages.send(human, c, send("rebuild-1", "one"), false);
        var second = messages.send(human, c, send("rebuild-2", "two"), false);
        jdbc.update("DELETE FROM message_index_task");

        mappers.searchRebuilds.start("restore");
        var closing = mappers.search(db, index, queries, accounts);
        closing.stopping();
        closing.rebuild();
        assertEquals(
                "building",
                jdbc.queryForObject("SELECT state FROM message_search_rebuild", String.class),
                "the rebuild stays recorded when the run stops");
        assertEquals(0L, jdbc.queryForObject("SELECT cursor_message FROM message_search_rebuild", Long.class));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM message_index_task", Long.class));

        var next = mappers.search(db, index, queries, accounts);
        next.rebuild();
        assertEquals(
                List.of(first.messageId(), second.messageId()),
                jdbc.queryForList(
                        "SELECT message_id FROM message_index_task WHERE operation='upsert' ORDER BY message_id",
                        Long.class));
        assertEquals(
                second.messageId(),
                jdbc.queryForObject("SELECT cursor_message FROM message_search_rebuild", Long.class));
    }

    @Test
    void searchRebuildWritesAPageWithOneStatementWhileItsConversationIsLocked() throws Exception {
        var index = new MessageSearchIndex(null, "duofolk-message-v1-") {
            @Override
            public Map<String, State> states(List<String> names) {
                var result = new java.util.LinkedHashMap<String, State>();
                names.forEach(name -> result.put(name, new State(true, Watermark.EMPTY)));
                return result;
            }

            @Override
            public boolean ensure(String name) {
                return false;
            }
        };
        long c = direct();
        var first = messages.send(human, c, send("rebuild-page-1", "one"), false);
        var second = messages.send(human, c, send("rebuild-page-2", "two"), false);
        jdbc.update("DELETE FROM message_index_task");

        mappers.searchRebuilds.start("restore");
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            // A send in progress holds the conversation row; the rebuild does not wait for it.
            var send = executor.submit(() -> db.transactions().executeWithoutResult(status -> {
                db.lock(c);
                locked.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            try {
                executor.submit(() ->
                                mappers.search(db, index, queries, accounts).rebuild())
                        .get(5, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            send.get(5, TimeUnit.SECONDS);
        }
        assertEquals(
                List.of(first.messageId(), second.messageId()),
                jdbc.queryForList("SELECT message_id FROM message_index_task ORDER BY message_id", Long.class));
        assertEquals(
                second.messageId(),
                jdbc.queryForObject("SELECT cursor_message FROM message_search_rebuild", Long.class));
    }

    @Test
    void lifecycleTargetsWaitForCancellationAndOldEventsCannotRemoveRestoredMembership() {
        long c = groups.create(human, new CreateGroupRequest("lifecycle", "Lifecycle", List.of("2", "3")));
        var events = events();
        String event = deactivation("cleanup", "3", 2);
        assertEquals("cleanup", events.handler().handle(event, properties("cleanup-task")));
        turns.fail = true;
        events.lifecycle().scan();
        assertEquals(
                "LIFECYCLE",
                jdbc.queryForObject("SELECT state FROM chat_account_event WHERE task_id='cleanup-task'", String.class));
        assertEquals(1, memberCount(c, 3), "a failed batch rolls back");
        assertTrue(receipts.sent.isEmpty());
        turns.fail = false;
        events.lifecycle().scan();
        assertEquals(0, memberCount(c, 3));
        assertEquals(List.of(new AccountEventReceiptClient.Receipt("cleanup-task", "cleanup", 0)), receipts.sent);
        jdbc.update("UPDATE chat_lifecycle_gate SET status='active',status_version=3 WHERE user_id=3");
        groups.invite(human, c, List.of("3"));
        long membership = jdbc.queryForObject(
                "SELECT membership_id FROM conversation_member WHERE conversation_id=? AND user_id=3", Long.class, c);
        // The broker delivers the event again: its row is found and nothing changes.
        events.apply(event, properties("cleanup-task"));
        events.lifecycle().scan();
        assertEquals(
                membership,
                jdbc.queryForObject(
                        "SELECT membership_id FROM conversation_member WHERE conversation_id=? AND user_id=3",
                        Long.class,
                        c));
        assertEquals(1, receipts.sent.size());
    }

    @Test
    void humanStatusDisconnectUsesAuthorizationVersionRatherThanStatusVersion() {
        var event = map(
                "eventId",
                "human-ban",
                "type",
                "UserStatusChanged",
                "schemaVersion",
                1,
                "aggregateType",
                "user",
                "aggregateId",
                "1",
                "aggregateVersion",
                "2",
                "occurredAt",
                Instant.now().truncatedTo(ChronoUnit.SECONDS),
                "data",
                Map.of("userId", "1", "status", "banned", "authorizationVersion", 8));
        events().apply(db.json.writeValueAsString(event), properties("human-ban-task"));
        assertEquals(7L, push.revocations.getFirst().get("maximumVersion"));
        assertEquals(4005, push.revocations.getFirst().get("code"));
        assertTrue(jdbc.queryForObject(
                "SELECT completed FROM chat_lifecycle_operation WHERE event_id='human-ban'", Boolean.class));
        assertTrue(receipts.sent.isEmpty(), "only an Agent cleanup has a receipt");
    }

    @Test
    void warningsRetainOriginalMultiTargetIdentityAndAreIdempotent() {
        var admin = mappers.administration(db, accounts, creation(), new PresenceService(push, accounts), turns);
        assertThrows(ApiException.class, () -> admin.warn(new WarningRequest("too-long", "3", "x".repeat(1001))));
        var old = accounts.users.get(3L);
        accounts.users.put(
                3L,
                new UserProfile(
                        old.id(),
                        old.type(),
                        old.nickname(),
                        old.language(),
                        old.avatarUrl(),
                        old.bio(),
                        old.owner(),
                        AccountStatus.DEACTIVATED));
        assertCode("USER_DEACTIVATED", () -> admin.warn(new WarningRequest("deactivated", "3", "Warning")));
        accounts.users.put(3L, old);
        var request = new WarningRequest("warning-1", "3", "Please check your Agent");
        // The warning and both notices commit together.
        assertEquals("completed", admin.warn(request).get("status"));
        admin.warn(request);
        assertCode("IDEMPOTENCY_CONFLICT", () -> admin.warn(new WarningRequest("warning-1", "3", "different")));
        assertEquals("completed", admin.status("warning-1").get("status"));
        assertEquals(
                List.of(1L, 3L),
                jdbc.queryForList(
                        "SELECT c.first_user_id FROM message m JOIN conversation c ON c.id = m.conversation_id"
                                + " WHERE c.kind = 'system' ORDER BY c.first_user_id",
                        Long.class));
        assertTrue(jdbc.queryForObject(
                "SELECT MIN(sent_at)>UTC_TIMESTAMP()-INTERVAL 1 MINUTE FROM message", Boolean.class));
    }

    @Test
    void currentAgentConnectionReplacementAndActualWebFramesFollowProtocol() throws Exception {
        var stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var unavailable = new AtomicBoolean();
        stub.createContext("/", exchange -> {
            var body = db.json.readTree(exchange.getRequestBody().readAllBytes());
            byte[] output = db.json.writeValueAsBytes(
                    unavailable.get()
                            ? ApiResponse.failure(ErrorCode.AUTH_SERVICE_UNAVAILABLE, "Unavailable", null, "test")
                            : ApiResponse.success(body, "test"));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(unavailable.get() ? 503 : 200, output.length);
            exchange.getResponseBody().write(output);
            exchange.close();
        });
        stub.start();
        try {
            var users = new UserServiceClient(new InternalServiceClient(
                    URI.create("http://127.0.0.1:" + stub.getAddress().getPort()),
                    "chat",
                    "test",
                    Clock.systemUTC(),
                    TestHttp.TIMEOUTS));
            var beans = new StaticListableBeanFactory();
            beans.addBean("push", push);
            beans.addBean("presence", new PresenceService(push, accounts));
            // The account record as the user service writes it: a replaced Agent connection loses its route, and
            // the change stream number is a field of the record.
            var record = new AccountCheck() {
                public void check(TicketAuthorization auth) {
                    users.recheck(auth);
                }

                @Override
                public boolean current(TicketAuthorization auth, String connection) {
                    check(auth);
                    return !push.closed.contains(connection + ":4002");
                }

                @Override
                public Map<String, String> checkReading(TicketAuthorization auth, List<String> fields) {
                    check(auth);
                    return fields.contains(Inbox.SEQUENCE)
                            ? Map.of(
                                    Inbox.SEQUENCE,
                                    Long.toString(notifications.inboxSeq(Long.parseLong(auth.subjectId()))))
                            : Map.of();
                }
            };
            var events = new ChatConnectionEvents(
                    users,
                    record,
                    db,
                    messages,
                    queries,
                    notifications,
                    turns,
                    TestSettings.chat(),
                    TestSettings.deployment(),
                    beans.getBeanProvider(ConnectionPush.class),
                    beans.getBeanProvider(PresenceService.class),
                    attachments,
                    mappers.connections,
                    mappers.lastOnline);
            var agentAuth =
                    new TicketAuthorization("3", UserType.AGENT, "1", "digest", 1, null, ConnectionChannel.AGENT);
            var first = new ConnectionContext("first", "A", agentAuth, "process", Instant.now());
            var second = new ConnectionContext("second", "B", agentAuth, "process", Instant.now());
            var agentHello =
                    db.json.readTree(Files.readString(Path.of("src/test/resources/fixtures/agent/v1/hello.json")));
            events.connected(first, agentHello);
            var welcome = events.connected(second, agentHello);
            var lastOnline =
                    jdbc.queryForObject("SELECT observed_at FROM agent_last_online WHERE agent_id=3", Timestamp.class);
            assertNotNull(lastOnline);
            assertEquals(List.of("first:4002"), push.closed);
            assertCode("CREDENTIAL_INVALID", () -> events.authorize(first));
            events.disconnected(first);
            events.authorize(second);
            unavailable.set(true);
            assertCode("AUTH_SERVICE_UNAVAILABLE", () -> events.authorize(second));
            unavailable.set(false);
            var wrong = agentHello.deepCopy();
            ((ObjectNode) wrong.path("data")).put("protocol", "0.1");
            assertCode("UPGRADE_REQUIRED", () -> events.connected(second, wrong));
            var local = agentHello.deepCopy();
            ((ObjectNode) local.path("data").path("client")).put("version", "0.0.0-local");
            var advertised =
                    (Map<?, ?>) ((Map<?, ?>) events.connected(second, local).get("data")).get("connector");
            assertEquals("0.0.0", advertised.get("minVersion"));
            var strict = new ChatConnectionEvents(
                    users,
                    users::recheck,
                    db,
                    messages,
                    queries,
                    notifications,
                    turns,
                    TestSettings.chat("0.2.0"),
                    TestSettings.deployment(),
                    beans.getBeanProvider(ConnectionPush.class),
                    beans.getBeanProvider(PresenceService.class),
                    attachments,
                    mappers.connections,
                    mappers.lastOnline);
            assertCode("UPGRADE_REQUIRED", () -> strict.connected(second, local));
            long c = direct();
            var webAuth = new TicketAuthorization(
                    "1", UserType.HUMAN, null, "digest", 1, "generation", ConnectionChannel.WEB);
            var web = new ConnectionContext("web", "A", webAuth, null, Instant.now());
            var hello = db.json.readTree(Files.readString(Path.of("src/test/resources/fixtures/web/v1/hello.json")));
            var captures = new ArrayList<Object>();
            captures.add(map("schema", "agent/v1/welcome.schema.json", "value", welcome));
            captures.add(map("schema", "web/v1/welcome.schema.json", "value", events.connected(web, hello)));
            var send = map(
                    "type",
                    "sendMessage",
                    "id",
                    "send",
                    "data",
                    map(
                            "conversationId",
                            "" + c,
                            "clientRequestId",
                            "frame-send",
                            "requestCreatedAt",
                            Instant.now().truncatedTo(ChronoUnit.SECONDS),
                            "content",
                            send("x", "frame text").content()));
            var accepted = events.frame(web, db.json.valueToTree(send));
            assertEquals("messageAccepted", accepted.get("type"));
            assertEquals("frame-send", ((Map<?, ?>) accepted.get("data")).get("clientRequestId"));
            assertFalse(((Map<?, ?>) accepted.get("data")).containsKey("viewVersion"));
            captures.add(map("schema", "web/v1/message-accepted.schema.json", "value", accepted));
            long seq = notifications.inboxSeq(1);
            assertTrue(seq > 0);
            var welcomed = (Map<?, ?>) events.connected(web, hello).get("data");
            assertEquals(Long.toString(seq), welcomed.get("inboxSeq"));
            assertEquals(Map.of("inboxSeq", Long.toString(seq)), events.ping(web));
            assertEquals(Map.of(), events.ping(second), "Agent pongs carry no change stream number");
            var synced = events.frame(
                    web, db.json.valueToTree(map("type", "syncInbox", "id", "sync", "data", map("afterSeq", "0"))));
            assertEquals("inboxSynced", synced.get("type"));
            assertEquals("sync", synced.get("replyTo"));
            var syncedData = (Map<?, ?>) synced.get("data");
            assertEquals(Long.toString(seq), syncedData.get("inboxSeq"));
            assertEquals((int) seq, ((List<?>) syncedData.get("events")).size());
            captures.add(map("schema", "web/v1/inbox-synced.schema.json", "value", synced));
            long message = jdbc.queryForObject(
                    "SELECT id FROM message WHERE conversation_id=? AND client_request_id='frame-send'", Long.class, c);
            long messageSeq = db.json
                    .readTree(db.json.writeValueAsString(queries.message(c, 1, message)))
                    .path("seq")
                    .asLong();
            var marked = events.frame(
                    web,
                    db.json.valueToTree(map(
                            "type",
                            "markRead",
                            "id",
                            "read",
                            "data",
                            map("conversationId", "" + c, "seq", Long.toString(messageSeq)))));
            assertEquals("readMarked", marked.get("type"));
            assertEquals(map("conversationId", "" + c, "readSeq", Long.toString(messageSeq)), marked.get("data"));
            captures.add(map("schema", "web/v1/read-marked.schema.json", "value", marked));
            // The sender read their own message when it was delivered, so the explicit mark changes nothing.
            assertTrue(inbox.of(1, "read").isEmpty());
            messages.send(new ChatActor(3, UserType.AGENT, 1L), c, send("from-agent", "hi"), true);
            events.frame(
                    web,
                    db.json.valueToTree(map(
                            "type",
                            "markRead",
                            "id",
                            "read-2",
                            "data",
                            map("conversationId", "" + c, "seq", Long.toString(messageSeq + 1)))));
            assertEquals(
                    List.of(Long.toString(messageSeq + 1)),
                    inbox.of(1, "read").stream().map(e -> e.get("readSeq")).toList());
            assertEquals(Map.of("inboxSeq", Long.toString(notifications.inboxSeq(1))), events.ping(web));
            for (var update : push.frames) {
                if (update.get("type").equals("inboxEvent")) {
                    captures.add(map("schema", "web/v1/inbox-event.schema.json", "value", update));
                }
            }
            // Web frames are built for their receiver; only Agent work is rechecked when it is routed.
            assertTrue(events.allowsPush(web, map("type", "inboxEvent", "data", Map.of())));
            var unsupported = events.frame(
                    second, db.json.valueToTree(map("type", "unknown", "id", "unknown", "data", Map.of())));
            assertTrue(db.json.writeValueAsString(unsupported).contains("" + ProtocolError.UNSUPPORTED_TYPE.code));
            events.disconnected(second);
            assertNotNull(
                    jdbc.queryForObject("SELECT observed_at FROM agent_last_online WHERE agent_id=3", Timestamp.class));
        } finally {
            stub.stop(0);
        }
    }

    /** An invitation whose member insert is held at {@code marker}, racing a deactivation of the invited Agent. */
    Future<?> inviteHeldAt(String marker, CountDownLatch entered, CountDownLatch release, long c) {
        var pausing = new StatementPause(source, marker, entered, release);
        var raceMappers = sharing(pausing);
        var raceDb = raceMappers.store(ids::incrementAndGet, db.json, new DataSourceTransactionManager(pausing));
        var raceGroups = raceMappers.groupService(raceDb, accounts, turns);
        return Executors.newVirtualThreadPerTaskExecutor().submit(() -> raceGroups.invite(human, c, List.of("3")));
    }

    @Test
    void aDeactivationBeforeTheMemberInsertKeepsTheAgentOutOfTheGroup() throws Exception {
        long c = groups.create(human, new CreateGroupRequest("fence-a", "Fence", List.of("2")));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var invite = inviteHeldAt("INSERT INTO conversation_member", entered, release, c);
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            // Nothing holds the Agent's gate yet, so the deactivation and its cleanup finish first.
            events().apply(deactivation("cleanup-a", "3", 2), properties("cleanup-a-task"));
            assertTrue(jdbc.queryForObject(
                    "SELECT completed FROM chat_lifecycle_operation WHERE event_id='cleanup-a'", Boolean.class));
        } finally {
            release.countDown();
        }
        var failure = assertThrows(ExecutionException.class, () -> invite.get(5, TimeUnit.SECONDS));
        assertEquals(
                "USER_DEACTIVATED", ((ApiException) failure.getCause()).error().name());
        assertEquals(0, memberCount(c, 3));
    }

    @Test
    void aDeactivationWaitsForAWrittenMemberAndItsCleanupThenRemovesIt() throws Exception {
        long c = groups.create(human, new CreateGroupRequest("fence-b", "Fence", List.of("2")));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        // Held after the member insert, before the join notice and the commit.
        var invite = inviteHeldAt("INSERT INTO message", entered, release, c);
        var events = events();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var cleanup = executor.submit(
                    () -> events.apply(deactivation("cleanup-ab", "3", 2), properties("cleanup-ab-task")));
            // The member insert read the Agent's gate, so the deactivation waits for the invitation to commit.
            assertThrows(TimeoutException.class, () -> cleanup.get(300, TimeUnit.MILLISECONDS));
            release.countDown();
            invite.get(5, TimeUnit.SECONDS);
            cleanup.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
        assertEquals(0, memberCount(c, 3));
        assertTrue(jdbc.queryForObject(
                "SELECT completed FROM chat_lifecycle_operation WHERE event_id='cleanup-ab'", Boolean.class));
    }

    @Test
    void committedAdmissionIsRemovedBeforeCompletionReceipt() {
        long c = groups.create(human, new CreateGroupRequest("fence-b", "Fence", List.of("2", "3")));
        receipts.fail = true;
        var events = events();
        events.apply(deactivation("cleanup-b", "3", 2), properties("cleanup-b-task"));
        assertEquals(0, memberCount(c, 3));
        assertTrue(jdbc.queryForObject(
                "SELECT completed FROM chat_lifecycle_operation WHERE event_id='cleanup-b'", Boolean.class));
        assertTrue(jdbc.queryForObject(
                "SELECT receipt_pending FROM chat_lifecycle_operation WHERE event_id='cleanup-b'", Boolean.class));
        // A refused receipt is sent again by the scan, after the cleanup.
        receipts.fail = false;
        events.lifecycle().scan();
        assertEquals(List.of(new AccountEventReceiptClient.Receipt("cleanup-b-task", "cleanup-b", 0)), receipts.sent);
        assertFalse(jdbc.queryForObject(
                "SELECT receipt_pending FROM chat_lifecycle_operation WHERE event_id='cleanup-b'", Boolean.class));
        events.lifecycle().scan();
        assertEquals(1, receipts.sent.size());
    }

    @Test
    void closedAdmissionRejectsNewGroupJoin() {
        long c = groups.create(human, new CreateGroupRequest("fence-closed", "Fence", List.of("2")));
        events().apply(deactivation("cleanup-closed", "3", 2), properties("cleanup-closed-task"));
        assertTrue(jdbc.queryForObject(
                "SELECT completed FROM chat_lifecycle_operation WHERE event_id='cleanup-closed'", Boolean.class));
        assertCode("USER_DEACTIVATED", () -> groups.invite(human, c, List.of("3")));
        assertEquals(0, memberCount(c, 3));
    }

    @Test
    void interruptedLifecycleRetriesUntilTheMemberIsRemoved() {
        long c = groups.create(human, new CreateGroupRequest("fence-d", "Fence", List.of("2", "3")));
        var events = events();
        turns.fail = true;
        events.apply(deactivation("cleanup-d", "3", 2), properties("cleanup-d-task"));
        assertEquals(
                "LIFECYCLE",
                jdbc.queryForObject(
                        "SELECT state FROM chat_account_event WHERE task_id='cleanup-d-task'", String.class));
        assertEquals(1, memberCount(c, 3));
        assertFalse(jdbc.queryForObject(
                "SELECT completed FROM chat_lifecycle_operation WHERE event_id='cleanup-d'", Boolean.class));

        turns.fail = false;
        events.lifecycle().scan();
        assertEquals(0, memberCount(c, 3));
        assertTrue(jdbc.queryForObject(
                "SELECT completed FROM chat_lifecycle_operation WHERE event_id='cleanup-d'", Boolean.class));
    }

    /**
     * A plain send is its one conditional insert, which also reads the group status: no lock statement before it and
     * no other statement until its delivery. A refused send then reads why, on that path only.
     */
    @Test
    void aSendIsOneConditionalInsertAndARefusalReadsWhy() {
        long c = groups.create(human, new CreateGroupRequest("send-insert", "Send insert", List.of("2")));
        var sql = new CopyOnWriteArrayList<String>();
        var service = recordedService(sql, new ChatTestSupport.MemoryInbox(push));
        sql.clear();
        service.send(human, c, send("one-insert", "plain body"), false);
        var send = sql.subList(0, committed(sql) + 1);
        assertEquals(1, send.size(), () -> String.join("\n", send));
        assertTrue(send.getFirst().startsWith("INSERT INTO message("), send.getFirst());
        assertTrue(send.getFirst().contains("LEFT JOIN chat_group"), send.getFirst());
        assertTrue(sql.stream().noneMatch(s -> s.contains("FOR UPDATE")), () -> String.join("\n", sql));

        sql.clear();
        assertCode(
                "NOT_MEMBER",
                () -> service.send(new ChatActor(6, UserType.HUMAN, null), c, send("outsider", "not a member"), false));
        assertEquals(2, sql.size(), () -> String.join("\n", sql));
        assertTrue(sql.get(1).contains("AS retainedId"), sql.get(1));
        assertCode("NOT_FOUND", () -> messages.send(human, c + 1_000_000, send("nowhere", "no such chat"), false));
    }

    /**
     * A membership change holds the conversation row; the conditional insert of a send meanwhile waits for it and
     * then reads the rows as the change left them, so a sender removed under it is refused.
     */
    @Test
    void aSendWaitingForTheLockSeesItsSenderRemovedUnderIt() throws Exception {
        long c = groups.create(human, new CreateGroupRequest("lock-race", "Lock race", List.of("2")));
        var locked = new CountDownLatch(1);
        var removed = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var holder = executor.submit(() -> db.transactions().execute(status -> {
                db.lock(c);
                locked.countDown();
                try {
                    removed.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                // Remove the waiting sender's membership while their send waits for this transaction's lock.
                mappers.members.deleteMember(c, 2);
                return null;
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            var send = executor.submit(() -> messages.send(
                    new ChatActor(2, UserType.HUMAN, null), c, send("raced", "removed while waiting"), false));
            awaitSendWaitingForTheLock();
            removed.countDown();
            var failure = assertThrows(ExecutionException.class, () -> send.get(10, TimeUnit.SECONDS));
            var rejected = assertInstanceOf(ApiException.class, failure.getCause());
            assertEquals("NOT_MEMBER", rejected.error().name());
            holder.get(5, TimeUnit.SECONDS);
        }
        assertEquals(
                0,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM message WHERE conversation_id=? AND kind='user'", Integer.class, c));
    }

    /** Waits until the server shows the send's conditional insert waiting; the poll is the sync point. */
    void awaitSendWaitingForTheLock() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            try (var connection = source.getConnection();
                    var statement = connection.createStatement();
                    var result = statement.executeQuery("SHOW FULL PROCESSLIST")) {
                while (result.next()) {
                    var info = result.getString("Info");
                    if (info != null && info.contains("conversation_member") && info.contains("INSERT INTO message(")) {
                        return;
                    }
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("No send was observed waiting for the conversation lock");
    }

    static final class StatementPause extends DelegatingDataSource {
        final String marker;
        final CountDownLatch entered;
        final CountDownLatch release;
        final AtomicBoolean armed = new AtomicBoolean(true);

        StatementPause(DataSource source, String marker, CountDownLatch entered, CountDownLatch release) {
            super(source);
            this.marker = marker;
            this.entered = entered;
            this.release = release;
        }

        @Override
        public Connection getConnection() throws SQLException {
            return new PausingStatement(super.getConnection(), marker, entered, release, armed);
        }
    }

    static final class PausingStatement extends DelegatingConnection {
        final String marker;
        final CountDownLatch entered;
        final CountDownLatch release;
        final AtomicBoolean armed;

        PausingStatement(
                Connection delegate,
                String marker,
                CountDownLatch entered,
                CountDownLatch release,
                AtomicBoolean armed) {
            super(delegate);
            this.marker = marker;
            this.entered = entered;
            this.release = release;
            this.armed = armed;
        }

        @Override
        public PreparedStatement prepareStatement(String sql) throws SQLException {
            if (sql != null && sql.contains(marker) && armed.compareAndSet(true, false)) {
                entered.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            return super.prepareStatement(sql);
        }
    }

    static class DelegatingConnection implements Connection {
        final Connection delegate;

        DelegatingConnection(Connection delegate) {
            this.delegate = delegate;
        }

        public PreparedStatement prepareStatement(String sql) throws SQLException {
            return delegate.prepareStatement(sql);
        }

        public <T> T unwrap(Class<T> iface) throws SQLException {
            return delegate.unwrap(iface);
        }

        public boolean isWrapperFor(Class<?> iface) throws SQLException {
            return delegate.isWrapperFor(iface);
        }

        public Statement createStatement() throws SQLException {
            return delegate.createStatement();
        }

        public CallableStatement prepareCall(String sql) throws SQLException {
            return delegate.prepareCall(sql);
        }

        public String nativeSQL(String sql) throws SQLException {
            return delegate.nativeSQL(sql);
        }

        public void setAutoCommit(boolean autoCommit) throws SQLException {
            delegate.setAutoCommit(autoCommit);
        }

        public boolean getAutoCommit() throws SQLException {
            return delegate.getAutoCommit();
        }

        public void commit() throws SQLException {
            delegate.commit();
        }

        public void rollback() throws SQLException {
            delegate.rollback();
        }

        public void close() throws SQLException {
            delegate.close();
        }

        public boolean isClosed() throws SQLException {
            return delegate.isClosed();
        }

        public DatabaseMetaData getMetaData() throws SQLException {
            return delegate.getMetaData();
        }

        public void setReadOnly(boolean readOnly) throws SQLException {
            delegate.setReadOnly(readOnly);
        }

        public boolean isReadOnly() throws SQLException {
            return delegate.isReadOnly();
        }

        public void setCatalog(String catalog) throws SQLException {
            delegate.setCatalog(catalog);
        }

        public String getCatalog() throws SQLException {
            return delegate.getCatalog();
        }

        public void setTransactionIsolation(int level) throws SQLException {
            delegate.setTransactionIsolation(level);
        }

        public int getTransactionIsolation() throws SQLException {
            return delegate.getTransactionIsolation();
        }

        public SQLWarning getWarnings() throws SQLException {
            return delegate.getWarnings();
        }

        public void clearWarnings() throws SQLException {
            delegate.clearWarnings();
        }

        public Statement createStatement(int resultSetType, int resultSetConcurrency) throws SQLException {
            return delegate.createStatement(resultSetType, resultSetConcurrency);
        }

        public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency)
                throws SQLException {
            return delegate.prepareStatement(sql, resultSetType, resultSetConcurrency);
        }

        public CallableStatement prepareCall(String sql, int resultSetType, int resultSetConcurrency)
                throws SQLException {
            return delegate.prepareCall(sql, resultSetType, resultSetConcurrency);
        }

        public Map<String, Class<?>> getTypeMap() throws SQLException {
            return delegate.getTypeMap();
        }

        public void setTypeMap(Map<String, Class<?>> map) throws SQLException {
            delegate.setTypeMap(map);
        }

        public void setHoldability(int holdability) throws SQLException {
            delegate.setHoldability(holdability);
        }

        public int getHoldability() throws SQLException {
            return delegate.getHoldability();
        }

        public Savepoint setSavepoint() throws SQLException {
            return delegate.setSavepoint();
        }

        public Savepoint setSavepoint(String name) throws SQLException {
            return delegate.setSavepoint(name);
        }

        public void rollback(Savepoint savepoint) throws SQLException {
            delegate.rollback(savepoint);
        }

        public void releaseSavepoint(Savepoint savepoint) throws SQLException {
            delegate.releaseSavepoint(savepoint);
        }

        public Statement createStatement(int resultSetType, int resultSetConcurrency, int resultSetHoldability)
                throws SQLException {
            return delegate.createStatement(resultSetType, resultSetConcurrency, resultSetHoldability);
        }

        public PreparedStatement prepareStatement(
                String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
            return delegate.prepareStatement(sql, resultSetType, resultSetConcurrency, resultSetHoldability);
        }

        public CallableStatement prepareCall(
                String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
            return delegate.prepareCall(sql, resultSetType, resultSetConcurrency, resultSetHoldability);
        }

        public PreparedStatement prepareStatement(String sql, int autoGeneratedKeys) throws SQLException {
            return delegate.prepareStatement(sql, autoGeneratedKeys);
        }

        public PreparedStatement prepareStatement(String sql, int[] columnIndexes) throws SQLException {
            return delegate.prepareStatement(sql, columnIndexes);
        }

        public PreparedStatement prepareStatement(String sql, String[] columnNames) throws SQLException {
            return delegate.prepareStatement(sql, columnNames);
        }

        public Clob createClob() throws SQLException {
            return delegate.createClob();
        }

        public Blob createBlob() throws SQLException {
            return delegate.createBlob();
        }

        public NClob createNClob() throws SQLException {
            return delegate.createNClob();
        }

        public SQLXML createSQLXML() throws SQLException {
            return delegate.createSQLXML();
        }

        public boolean isValid(int timeout) throws SQLException {
            return delegate.isValid(timeout);
        }

        public void setClientInfo(String name, String value) throws SQLClientInfoException {
            delegate.setClientInfo(name, value);
        }

        public void setClientInfo(Properties properties) throws SQLClientInfoException {
            delegate.setClientInfo(properties);
        }

        public String getClientInfo(String name) throws SQLException {
            return delegate.getClientInfo(name);
        }

        public Properties getClientInfo() throws SQLException {
            return delegate.getClientInfo();
        }

        public Array createArrayOf(String typeName, Object[] elements) throws SQLException {
            return delegate.createArrayOf(typeName, elements);
        }

        public Struct createStruct(String typeName, Object[] attributes) throws SQLException {
            return delegate.createStruct(typeName, attributes);
        }

        public void setSchema(String schema) throws SQLException {
            delegate.setSchema(schema);
        }

        public String getSchema() throws SQLException {
            return delegate.getSchema();
        }

        public void abort(Executor executor) throws SQLException {
            delegate.abort(executor);
        }

        public void setNetworkTimeout(Executor executor, int milliseconds) throws SQLException {
            delegate.setNetworkTimeout(executor, milliseconds);
        }

        public int getNetworkTimeout() throws SQLException {
            return delegate.getNetworkTimeout();
        }
    }

    /** An Agent's deactivation, as the user service publishes it. */
    String deactivation(String eventId, String agentId, long version) {
        return db.json.writeValueAsString(map(
                "eventId",
                eventId,
                "type",
                "AgentStatusChanged",
                "schemaVersion",
                1,
                "aggregateType",
                "agent",
                "aggregateId",
                agentId,
                "aggregateVersion",
                Long.toString(version),
                "occurredAt",
                Instant.now().truncatedTo(ChronoUnit.SECONDS),
                "data",
                Map.of("agentId", agentId, "ownerId", "1", "status", "deactivated", "operationId", eventId)));
    }

    static Map<String, String> properties(String task) {
        return Map.of("taskId", task, "purpose", "account-event", "target", "chat", "recoveryGeneration", "0");
    }

    int memberCount(long conversation, long user) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM conversation_member WHERE conversation_id=? AND user_id=?",
                Integer.class,
                conversation,
                user);
    }

    static final class BlockingIds implements IdGenerator {
        final AtomicLong delegate;
        final AtomicBoolean armed = new AtomicBoolean();
        final CountDownLatch reached = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        BlockingIds(AtomicLong delegate) {
            this.delegate = delegate;
        }

        public long nextId() {
            if (armed.compareAndSet(true, false)) {
                reached.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            return delegate.incrementAndGet();
        }
    }

    static final class CountingTransactions implements PlatformTransactionManager {
        final PlatformTransactionManager delegate;
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch paused = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        volatile boolean armed;

        CountingTransactions(PlatformTransactionManager delegate) {
            this.delegate = delegate;
        }

        public TransactionStatus getTransaction(TransactionDefinition definition) {
            if (armed && calls.incrementAndGet() == 3) {
                paused.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            return delegate.getTransaction(definition);
        }

        public void commit(TransactionStatus status) {
            delegate.commit(status);
        }

        public void rollback(TransactionStatus status) {
            delegate.rollback(status);
        }
    }

    void assertCode(String name, Runnable action) {
        assertEquals(name, assertThrows(ApiException.class, action::run).error().name());
    }
}
