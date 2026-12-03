package com.duofolk.chat.delivery;

import com.duofolk.chat.ChatTestDb;
import com.duofolk.chat.TestSettings;
import com.duofolk.chat.attachment.AttachmentService;
import com.duofolk.chat.connection.ChatConnectionEvents;
import com.duofolk.chat.connection.ConnectionContext;
import com.duofolk.chat.connection.ConnectionPush;
import com.duofolk.chat.connection.ConnectionRoutes;
import com.duofolk.chat.connection.PresenceService;
import com.duofolk.chat.connection.RedisConnectionRoutes;
import com.duofolk.chat.conversation.ValkeyConversationSequences;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.chat.messaging.ChatTestSupport;
import com.duofolk.chat.messaging.ConversationNotifications;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.messaging.GroupService;
import com.duofolk.chat.messaging.Inbox;
import com.duofolk.chat.messaging.MessageService;
import com.duofolk.chat.messaging.dto.CreateGroupRequest;
import com.duofolk.chat.messaging.dto.MessageContent;
import com.duofolk.chat.messaging.dto.SendMessageRequest;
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
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * MySQL and Valkey containers with the turn machinery of chat on them, for counting what a turn's frames send.
 * Users 1 to 12 are people except the Agents 3 (owned by 1) and 4 (owned by 2); all are friends. Account reads go
 * to a fake that counts each call as one HTTP request; Agent records and routes are in Valkey as user writes them.
 */
final class TurnFixture implements AutoCloseable {
    static final long AGENT = 3;
    static final String CONNECTION = "connection";
    static final ChatActor FIRST = new ChatActor(1, UserType.HUMAN, null);

    final MySQLContainer<?> mysql;
    final GenericContainer<?> valkey;
    final HikariDataSource source;
    final JdbcTemplate jdbc;
    final TestRedis connection;
    final StringRedisTemplate redis;
    final AccessCounter counter;
    final AtomicLong ids = new AtomicLong(10000);

    ChatTestDb mappers;
    ConversationStore db;
    Accounts accounts;
    AttachmentService attachments;
    ConversationTurns turns;
    DeliveryBridge bridge;
    DeliveryWorker worker;
    RoutedPush push;
    Inbox inbox;
    MessageService messages;
    ValkeyConversationSequences sequences;
    GroupService groups;
    ChatConnectionEvents events;

    /**
     * The test push, which can also follow real routes: with {@link #routes} set, an Agent's connections are its
     * registered routes, and closing a connection removes its route as the connection's cleanup would.
     */
    static final class RoutedPush extends ChatTestSupport.Push {
        volatile ConnectionRoutes routes;
        /** Runs for each frame a user receives, before it is recorded. */
        volatile java.util.function.Consumer<Map<String, Object>> received = frame -> {};

        @Override
        public void user(long user, Map<String, Object> frame) {
            received.accept(frame);
            super.user(user, frame);
        }

        @Override
        public void closeConnection(long user, String connection, int code) {
            super.closeConnection(user, connection, code);
            var target = routes;
            if (target instanceof RedisConnectionRoutes redis) {
                redis.remove(context(user, connection));
            }
        }

        @Override
        public List<String> connections(long user) {
            var target = routes;
            return target == null
                    ? super.connections(user)
                    : target.routes(user).stream()
                            .map(ConnectionRoutes.Route::connection)
                            .toList();
        }
    }

    static ConnectionContext context(long agent, String id) {
        return context(agent, id, Instant.now());
    }

    static ConnectionContext context(long agent, String id, Instant openedAt) {
        var auth = new TicketAuthorization(
                Long.toString(agent), UserType.AGENT, "1", "d", 1, null, ConnectionChannel.AGENT);
        return new ConnectionContext(id, "replica", auth, "process", openedAt);
    }

    /** The fake account service: each call is one request to the user service. */
    final class Accounts extends ChatTestSupport.Accounts {
        @Override
        public UserProfile profile(long id) {
            counter.http();
            return super.profile(id);
        }

        @Override
        public Map<Long, UserProfile> profiles(Collection<Long> ids) {
            counter.http();
            var result = new LinkedHashMap<Long, UserProfile>();
            ids.forEach(id -> {
                if (users.containsKey(id)) {
                    result.put(id, users.get(id));
                }
            });
            return result;
        }

        @Override
        public boolean friends(long a, long b) {
            counter.http();
            return super.friends(a, b);
        }

        @Override
        public Map<Long, UserProfile> displayProfiles(Collection<Long> ids) {
            counter.http();
            var result = new LinkedHashMap<Long, UserProfile>();
            ids.forEach(id -> result.put(id, users.get(id)));
            return result;
        }

        @Override
        public Map<Long, UserProfile> displayProfiles(
                Collection<Long> ids, java.util.function.Consumer<Runnable> later) {
            return displayProfiles(ids);
        }
    }

    TurnFixture() {
        DockerRequirement.check();
        mysql = IntegrationContainers.mysql()
                // As application.yml: a send and a delivery send several statements at once.
                .withUrlParam("allowMultiQueries", "true")
                .withDatabaseName("chat_turns")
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
        TestSchema.apply(source, "chat");
        counter = new AccessCounter().count(mysql).count(connection);
    }

    /** Empty tables and Valkey, and new services on them. */
    void reset() {
        for (String table : jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE()", String.class)) {
            jdbc.execute("TRUNCATE TABLE `" + table + "`");
        }
        redis.execute((RedisCallback<Object>) c -> {
            c.serverCommands().flushAll();
            return null;
        });
        mappers = new ChatTestDb(jdbc);
        accounts = new Accounts();
        for (long i = 1; i <= 12; i++) {
            accounts.add(i, i == 3 || i == 4 ? "agent" : "human", i == 3 ? Long.valueOf(1) : i == 4 ? 2L : null);
        }
        for (long i = 1; i <= 12; i++) {
            for (long j = i + 1; j <= 12; j++) {
                accounts.friend(i, j);
            }
        }
        var manager = new DataSourceTransactionManager(source);
        db = mappers.store(ids::incrementAndGet, JacksonDefaults.mapper(), manager);
        push = new RoutedPush();
        attachments = mappers.attachments(
                db, accounts, new ChatTestSupport.Objects(), "https://example.org", "/chat", "secret", 1024);
        var beans = new StaticListableBeanFactory();
        turns = mappers.turns(db, Clock.systemUTC(), 0, beans.getBeanProvider(MessageService.class));
        var runtimes = new AgentRuntimes(new RedisRuntimeStore(redis, db.json), accounts, push);
        bridge = new DeliveryBridge(
                db.json,
                mappers.delivery(),
                turns,
                accounts,
                runtimes,
                push,
                beans.getBeanProvider(DeliveryWorker.class));
        beans.addBean("bridge", bridge);
        mappers.beans.addBean("turns", bridge);
        var view = mappers.view(db, accounts, attachments, bridge);
        inbox = new Inbox(redis, push);
        var fanout = mappers.fanout(db, view, inbox, new SimpleMeterRegistry());
        mappers.beans.addBean("fanout", fanout);
        mappers.beans.addBean("inbox", inbox);
        mappers.beans.addBean("notifications", mappers.notifications(fanout, inbox));
        worker = new DeliveryWorker(
                db.json,
                mappers.delivery(),
                turns,
                mappers.prompts(db, attachments, ZoneId.of("UTC")),
                accounts,
                push,
                mappers.beans.getBeanProvider(ConversationNotifications.class),
                new SimpleMeterRegistry(),
                Clock.systemUTC(),
                600);
        beans.addBean("worker", worker);
        sequences = new ValkeyConversationSequences(redis, mappers.sequenceMapper, Duration.ofDays(7));
        messages =
                mappers.messageService(db, accounts, attachments, mappers.mutations(db, accounts, bridge), sequences);
        beans.addBean("messages", messages);
        var queries = mappers.queries(
                db, accounts, attachments, bridge, view, mappers.summaries(db), mappers.history(db, view));
        mappers.beans.addBean("queries", queries);
        groups = mappers.groupService(db, accounts, bridge, sequences, Runnable::run);
        // Never called: the Agent's record below is complete, so no frame check asks the user service.
        var users = new UserServiceClient(new InternalServiceClient(
                URI.create("http://127.0.0.1:9"), "chat", "test", Clock.systemUTC(), TestHttp.TIMEOUTS));
        var pushes = new StaticListableBeanFactory();
        pushes.addBean("push", push);
        pushes.addBean("presence", new PresenceService(push, accounts, redis));
        events = new ChatConnectionEvents(
                users,
                new AccountRecords(redis, users),
                db,
                messages,
                queries,
                null,
                bridge,
                TestSettings.chat(),
                TestSettings.deployment(),
                pushes.getBeanProvider(ConnectionPush.class),
                pushes.getBeanProvider(PresenceService.class),
                attachments,
                mappers.connections,
                mappers.lastOnline);
        online(AGENT, 1, CONNECTION);
    }

    /** The Agent's record as user writes it, with the route of its current connection, and its connection row. */
    void online(long agent, long owner, String id) {
        var hash = redis.opsForHash();
        hash.put(
                AccountRecord.key(Long.toString(agent)),
                AccountRecord.AGENT,
                ("{\"a\":1,\"b\":1,\"data\":{\"id\":%d,\"ownerId\":%d,\"status\":\"active\",\"statusVersion\":1,"
                                + "\"ownerStatus\":\"active\",\"ownerStatusVersion\":1,\"digest\":\"d\"}}")
                        .formatted(agent, owner));
        hash.put(
                AccountRecord.key(Long.toString(agent)),
                AccountRecord.ROUTE + id,
                "{\"connection\":\"%s\",\"replica\":\"replica\",\"openedAt\":1,\"channel\":\"agent\"}".formatted(id));
        jdbc.update(
                "INSERT INTO agent_connection(agent_id,connection_id,connector_instance_id,replica_id,"
                        + "account_status_version,connected_at) VALUES (?,?,'process','replica',1,'2000-01-01') "
                        + "ON DUPLICATE KEY UPDATE connection_id=VALUES(connection_id)",
                agent,
                id);
        push.online.add(agent);
    }

    ConnectionContext agentConnection() {
        return context(AGENT, CONNECTION);
    }

    /** The direct conversation of the first person and their Agent. */
    long direct() {
        return mappers.direct(
                mappers.creation(ids::incrementAndGet, db.json, accounts, sequences),
                new DataSourceTransactionManager(source),
                1,
                AGENT);
    }

    /** A group of {@code size} members: the first person, their Agent and other people. */
    long group(int size) {
        var invited = new ArrayList<String>();
        invited.add(Long.toString(AGENT));
        for (long user = 5; invited.size() < size - 1; user++) {
            invited.add(Long.toString(user));
        }
        return groups.create(FIRST, new CreateGroupRequest(UUID.randomUUID().toString(), "Group", invited));
    }

    /** The first person's message; in a group it mentions the Agent. Returns the turn it started. */
    long trigger(long conversation, boolean mention) {
        String text = mention ? "@{" + AGENT + "} hello" : "hello";
        var mentions = mention ? List.of(Long.toString(AGENT)) : List.<String>of();
        long message = messages.send(
                        FIRST,
                        conversation,
                        new SendMessageRequest(
                                UUID.randomUUID().toString(),
                                Instant.now(),
                                new MessageContent("markdown", text, mentions, List.of())),
                        false)
                .messageId();
        return jdbc.queryForObject(
                "SELECT turn_id FROM agent_turn WHERE conversation_id=? AND trigger_message_id=?",
                Long.class,
                conversation,
                message);
    }

    /** Sends the conversation's next turn to the Agent's connection, as a wakeup does. */
    void deliver(long conversation) {
        worker.send(AGENT, CONNECTION, conversation);
    }

    /** A frame of the Agent's connection as the connection handles it: the frame check, then the frame. */
    Map<String, Object> frame(String type, Map<String, Object> data) {
        var agent = agentConnection();
        events.authorize(agent);
        return bridge.agentFrame(AGENT, CONNECTION, type, data);
    }

    List<Map<String, Object>> pushed(long user, String type) {
        return push.frames.stream()
                .filter(frame -> "inboxEvent".equals(frame.get("type")))
                .map(frame -> (Map<String, Object>) frame.get("data"))
                .filter(data -> type.equals(data.get("kind")))
                .toList();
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
