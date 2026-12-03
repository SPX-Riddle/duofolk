package com.duofolk.chat.messaging;

import com.duofolk.chat.ChatTestDb;
import com.duofolk.chat.TestSettings;
import com.duofolk.chat.attachment.AttachmentService;
import com.duofolk.chat.connection.ChatConnectionEvents;
import com.duofolk.chat.connection.ConnectionContext;
import com.duofolk.chat.connection.ConnectionPush;
import com.duofolk.chat.conversation.ValkeyConversationSequences;
import com.duofolk.chat.delivery.ConversationTurns;
import com.duofolk.chat.messaging.dto.CreateGroupRequest;
import com.duofolk.chat.messaging.dto.MessageContent;
import com.duofolk.chat.messaging.dto.SendMessageRequest;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.user.AccountRecords;
import com.duofolk.chat.user.TicketAuthorization;
import com.duofolk.chat.user.UserProfile;
import com.duofolk.chat.user.UserServiceClient;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.AccountRecord;
import com.duofolk.common.test.AccessCounter;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestHttp;
import com.duofolk.common.test.TestRedis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.common.web.InternalServiceClient;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * MySQL and Valkey containers with the real read paths of chat on them, and the data the read tests render: every
 * relation a message can have. Account reads go to a fake that counts each call as one HTTP request.
 */
final class ReadFixture implements AutoCloseable {
    static final ChatActor FIRST = new ChatActor(1, UserType.HUMAN, null);
    static final ChatActor SECOND = new ChatActor(2, UserType.HUMAN, null);
    /** The Agent of {@link #FIRST}. */
    static final long AGENT = 3;
    /** A member who joins a group late. */
    static final ChatActor LATE = new ChatActor(5, UserType.HUMAN, null);

    final MySQLContainer<?> mysql;
    final GenericContainer<?> valkey;
    final HikariDataSource source;
    final JdbcTemplate jdbc;
    final TestRedis connection;
    final StringRedisTemplate redis;
    final AccessCounter counter;
    final ChatTestDb mappers;
    final AtomicLong ids = new AtomicLong(10000);
    /** Transactions begun through the services' own transaction manager. */
    final AtomicInteger transactions = new AtomicInteger();
    /** While set, deliveries and the work a send leaves for after its receipt wait in {@link #deferred}. */
    volatile boolean defer;

    final List<Runnable> deferred = new CopyOnWriteArrayList<>();
    final StoppingPush push = new StoppingPush();

    ConversationStore db;
    ValkeyConversationSequences sequences;
    Accounts accounts;
    AttachmentService attachments;
    ConversationTurns turnRecords;
    ConversationMessageView view;
    Inbox inbox;
    MessageFanout fanout;
    ConversationNotifications notifications;
    MessageService messages;
    ConversationQueries queries;
    GroupService groups;
    MessageReactions reactions;

    /** Thrown by the push while {@link StoppingPush#stop} is set, so a delivery ends where the receivers get it. */
    static final class Stopped extends RuntimeException {
        Stopped() {
            super("Delivery stopped at the push", null, false, false);
        }
    }

    static final class StoppingPush extends ChatTestSupport.Push {
        volatile boolean stop;

        @Override
        public void deliver(List<ConnectionPush.Delivery> deliveries) {
            if (stop) {
                throw new Stopped();
            }
            super.deliver(deliveries);
        }
    }

    /** The fake account service: each call is one request to the user service. */
    final class Accounts extends ChatTestSupport.Accounts {
        @Override
        public UserProfile profile(long id) {
            counter.http();
            return super.profile(id);
        }

        @Override
        public Map<Long, UserProfile> displayProfiles(Collection<Long> users) {
            counter.http();
            var result = new LinkedHashMap<Long, UserProfile>();
            users.forEach(user -> result.put(user, this.users.get(user)));
            return result;
        }

        /** One batch request, for up to 100 users. */
        @Override
        public Map<Long, List<Long>> friendIds(Collection<Long> users) {
            counter.http();
            return super.friendIds(users);
        }

        /** One batch request, however many pairs. */
        @Override
        public Map<Long, String> remarks(Map<Long, Long> peers) {
            counter.http();
            var result = new java.util.HashMap<Long, String>();
            peers.forEach((user, peer) -> {
                if (super.friends(user, peer)) {
                    result.put(user, "Private " + peer);
                }
            });
            return result;
        }

        /** One batch request, however many peers. */
        @Override
        public Map<Long, String> remarksOf(long user, Collection<Long> peers) {
            counter.http();
            var result = new java.util.HashMap<Long, String>();
            peers.stream()
                    .filter(peer -> super.friends(user, peer))
                    .forEach(peer -> result.put(peer, "Private " + peer));
            return result;
        }
    }

    ReadFixture() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql()
                // As application.yml: a send and a delivery send several statements at once.
                .withUrlParam("allowMultiQueries", "true")
                // Counts the requests: several statements sent together travel as one.
                .withUrlParam("queryInterceptors", MysqlRounds.class.getName())
                .withDatabaseName("chat_reads")
                .withUrlParam("connectionTimeZone", "UTC")
                .withUrlParam("forceConnectionTimeZoneToSession", "true")
                .withUrlParam("useLocalSessionState", "true");
        mysql.start();
        valkey = IntegrationContainers.valkey();
        valkey.start();
        connection = TestRedis.connect("redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379));
        redis = connection.template();
        source = new HikariDataSource();
        source.setJdbcUrl(mysql.getJdbcUrl());
        source.setUsername(mysql.getUsername());
        source.setPassword(mysql.getPassword());
        source.setMaximumPoolSize(12);
        jdbc = new JdbcTemplate(source);
        mappers = new ChatTestDb(jdbc);
        TestSchema.apply(source, "chat");
        counter = new AccessCounter().count(mysql).count(connection);
    }

    /** Empty tables and Valkey, and new services on them. */
    void reset() {
        defer = false;
        deferred.clear();
        push.stop = false;
        for (String table : jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE()", String.class)) {
            jdbc.execute("TRUNCATE TABLE `" + table + "`");
        }
        redis.execute((RedisCallback<Object>) c -> {
            c.serverCommands().flushAll();
            return null;
        });
        mappers.sequences.clear();
        accounts = new Accounts();
        for (long i = 1; i <= 6; i++) {
            accounts.add(i, i == 3 || i == 4 ? "agent" : "human", i == 3 ? Long.valueOf(1) : i == 4 ? 2L : null);
        }
        for (long i = 1; i <= 6; i++) {
            for (long j = i + 1; j <= 6; j++) {
                accounts.friend(i, j);
            }
        }
        var manager = new DataSourceTransactionManager(source) {
            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                transactions.incrementAndGet();
                super.doBegin(transaction, definition);
            }
        };
        db = mappers.store(ids::incrementAndGet, JacksonDefaults.mapper(), manager);
        ChatTestSupport.inject(db, "messageRetentionYears", 1);
        ChatTestSupport.inject(db, "thinkingRetentionDays", 30);
        attachments = mappers.attachments(
                db, accounts, new ChatTestSupport.Objects(), "https://example.org", "/chat", "secret", 1024);
        turnRecords = mappers.turns(db, Clock.systemUTC(), 0, mappers.beans.getBeanProvider(MessageService.class));
        // Turn states as production reads them; the rest of the turn machinery is not part of these reads.
        var turns = new ChatTestSupport.Turns() {
            @Override
            public List<Map<String, Object>> states(long c, long u, List<String> turnIds, List<String> messageIds) {
                return turnRecords.states(c, u, turnIds, messageIds);
            }
        };
        mappers.beans.addBean("turns", turns);
        view = mappers.view(db, accounts, attachments, turns);
        inbox = new Inbox(redis, push);
        fanout =
                new MessageFanout(
                        db,
                        mappers.messages,
                        mappers.members,
                        mappers.deletions,
                        view,
                        mappers.renderer(view),
                        inbox,
                        mappers.beans.getBeanProvider(TurnBridge.class),
                        mappers.beans.getBeanProvider(ConversationQueries.class),
                        new SimpleMeterRegistry()) {
                    @Override
                    public void changed(long conversation, long message) {
                        ChatValues.afterCommit(() -> later(() -> deliver(conversation, message)));
                    }

                    @Override
                    public void changedAll(long conversation, List<Long> changed) {
                        ChatValues.afterCommit(() -> later(() -> deliverChanged(conversation, changed)));
                    }

                    @Override
                    public void created(
                            MessageDO row,
                            ConversationMessageView.SentQuotes quotes,
                            java.util.List<com.duofolk.chat.conversation.entity.ConversationMemberDO> visible) {
                        ChatValues.afterCommit(
                                () -> later(() -> deliver(row.getConversationId(), row.getId(), row, quotes, visible)));
                    }

                    @Override
                    public void createdNotices(long conversation, List<Long> notices) {
                        ChatValues.afterCommit(() -> later(() -> deliverNotices(conversation, notices)));
                    }
                };
        mappers.beans.addBean("fanout", fanout);
        mappers.beans.addBean("inbox", inbox);
        notifications = mappers.notifications(fanout, inbox);
        mappers.beans.addBean("notifications", notifications);
        sequences = new ValkeyConversationSequences(redis, mappers.sequenceMapper, Duration.ofDays(7));
        messages = mappers.messageService(db, accounts, attachments, mappers.mutations(db, accounts, turns), sequences);
        queries = mappers.queries(
                db, accounts, attachments, turns, view, mappers.summaries(db), mappers.history(db, view));
        ChatTestSupport.inject(queries, "afterReply", (Executor) this::later);
        mappers.beans.addBean("queries", queries);
        groups = mappers.groupService(db, accounts, turns);
        reactions = mappers.reactions(db, accounts, queries, notifications);
    }

    /** A group of the first and second person, the first person's Agent and the late member. */
    long group(String name) {
        return groups.create(FIRST, new CreateGroupRequest(UUID.randomUUID().toString(), name, List.of("2", "3", "5")));
    }

    /**
     * Work that production runs on another thread after a commit or a receipt: waits in {@link #deferred} while
     * {@link #defer} is set, otherwise runs now on a thread of its own, as a committed transaction leaves it.
     */
    void later(Runnable work) {
        if (defer) {
            deferred.add(work);
            return;
        }
        try {
            Thread.ofVirtual().start(work).join();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Runs and forgets the deferred work, in order. */
    void runDeferred() {
        var work = List.copyOf(deferred);
        deferred.clear();
        work.forEach(Runnable::run);
    }

    /** The direct conversation of the first and the second person. */
    long direct() {
        return direct(1, 2);
    }

    /** The direct conversation of two friends, numbered by the fixture's Valkey counters. */
    long direct(long first, long second) {
        return mappers.direct(
                mappers.creation(ids::incrementAndGet, db.json, accounts, sequences),
                new DataSourceTransactionManager(source),
                first,
                second);
    }

    /** Humans 7 up to {@code last}, each a friend of everyone before them. */
    void people(long last) {
        for (long user = 7; user <= last; user++) {
            accounts.add(user, "human", null);
            for (long other = 1; other < user; other++) {
                accounts.friend(other, user);
            }
        }
    }

    /** The first person's web session in their account record, as the user service writes it. */
    void session() {
        var hash = redis.opsForHash();
        hash.put(AccountRecord.key("1"), AccountRecord.GUARD, "active:2:g");
        hash.put(
                AccountRecord.key("1"),
                AccountRecord.SESSION + "d1",
                "{\"userId\":\"1\",\"generation\":\"active:2:g\",\"authorizationVersion\":2,\"createdAt\":1,"
                        + "\"lastActiveAt\":1,\"expiresAt\":" + (System.currentTimeMillis() + 600_000) + "}");
    }

    /** A web connection of the first person, for that session. */
    static final ConnectionContext TAB = new ConnectionContext(
            "tab",
            "replica",
            new TicketAuthorization("1", UserType.HUMAN, null, "d1", 2, "active:2:g", ConnectionChannel.WEB),
            "process",
            Instant.now());

    /** The connection events on these services; the user service is never called while the session is valid. */
    ChatConnectionEvents events() {
        var users = new UserServiceClient(new InternalServiceClient(
                URI.create("http://127.0.0.1:9"), "chat", "test", Clock.systemUTC(), TestHttp.TIMEOUTS));
        return new ChatConnectionEvents(
                users,
                new AccountRecords(redis, users),
                db,
                messages,
                queries,
                notifications,
                null,
                TestSettings.chat(),
                TestSettings.deployment(),
                null,
                null,
                null,
                mappers.connections,
                mappers.lastOnline);
    }

    long send(long conversation, ChatActor sender, String text) {
        return send(conversation, sender, new MessageContent("markdown", text, List.of(), List.of()));
    }

    long send(long conversation, ChatActor sender, MessageContent content) {
        return messages.send(
                        sender,
                        conversation,
                        new SendMessageRequest(UUID.randomUUID().toString(), Instant.now(), content),
                        false)
                .messageId();
    }

    /**
     * Messages with every relation a page renders: a quoted source, a quote by the first person with two
     * attachments, two reactions and a failed turn, the Agent's reply with retained thinking, and a message the
     * first person deleted. Returns the four message IDs.
     */
    List<Long> unit(long conversation) {
        long quoted = send(conversation, SECOND, "a source to quote");
        long quoting = send(
                conversation,
                FIRST,
                new MessageContent("markdown", "quoting it", List.of(), List.of(), Long.toString(quoted)));
        attachment(conversation, quoting, Instant.now().plusSeconds(86400));
        attachment(conversation, quoting, Instant.now().minusSeconds(60));
        reactions.set(SECOND, conversation, quoting, "👍", true);
        reactions.set(FIRST, conversation, quoting, "🎉", true);
        long turn = turn(conversation, quoting, "failed", "{\"code\":\"RUNTIME_FAILED\"}");
        long reply = send(conversation, SECOND, "the reply");
        jdbc.update(
                "UPDATE message SET sender_id=?, sender_type='agent', turn_id=?, trigger_message_id=? "
                        + "WHERE conversation_id=? AND id=?",
                AGENT,
                turn,
                quoting,
                conversation,
                reply);
        jdbc.update(
                "INSERT INTO turn_thinking(conversation_id, turn_id, text, truncated, original_bytes, created_at) "
                        + "VALUES (?, ?, 'thinking', FALSE, 8, UTC_TIMESTAMP(3))",
                conversation,
                turn);
        long deleted = send(conversation, SECOND, "deleted by the first person");
        messages.delete(FIRST, conversation, deleted);
        return List.of(quoted, quoting, reply, deleted);
    }

    void attachment(long conversation, long message, Instant expires) {
        jdbc.update(
                "INSERT INTO message_attachment(conversation_id, id, message_id, object_id, name, mime_type, purpose,"
                        + " state, published_at, expires_at, size_bytes, sha256, source_conversation_id) VALUES"
                        + " (?, ?, ?, ?, 'file.txt', 'text/plain', 'normal', 'available', UTC_TIMESTAMP(3), ?, 4,"
                        + " REPEAT('a', 64), ?)",
                conversation,
                ids.incrementAndGet(),
                message,
                ids.incrementAndGet(),
                java.sql.Timestamp.from(expires),
                conversation);
    }

    /** A turn of the first person's Agent triggered by the first person's message. */
    long turn(long conversation, long trigger, String state, String error) {
        long turn = ids.incrementAndGet();
        long seq = jdbc.queryForObject(
                "SELECT seq FROM message WHERE conversation_id=? AND id=?", Long.class, conversation, trigger);
        jdbc.update(
                "INSERT INTO agent_turn(conversation_id, turn_id, trigger_message_id, trigger_seq, agent_id,"
                        + " membership_id, context_epoch, context_from_seq, context_to_seq, prompt_version, state,"
                        + " trigger_sent_at, error, trigger_sender_id, trigger_sender_type, owner_id, created_at,"
                        + " updated_at) VALUES (?, ?, ?, ?, ?, 1, 1, 1, 0, 'v1', ?, UTC_TIMESTAMP(3), ?, 1, 'human', 1,"
                        + " UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))",
                conversation,
                turn,
                trigger,
                seq,
                AGENT,
                state,
                error);
        return turn;
    }

    void report(String operation, int count, AccessCounter.Counts used) {
        System.out.printf(
                "ACCESS %s %d: MySQL %d, Valkey %d, HTTP %d%n",
                operation, count, used.mysql(), used.valkey(), used.http());
    }

    @Override
    public void close() {
        counter.close();
        connection.close();
        source.close();
        valkey.stop();
        mysql.stop();
    }
}
