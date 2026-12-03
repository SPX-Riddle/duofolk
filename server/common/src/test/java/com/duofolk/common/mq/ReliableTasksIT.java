package com.duofolk.common.mq;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestMybatis;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class ReliableTasksIT {
    @Test
    void crashReplayDeliveryAndRollbackKeepBusinessEffectsAtomic() throws Exception {
        DockerRequirement.check();
        try (var mysql = IntegrationContainers.mysql()) {
            mysql.start();
            var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            var jdbc = new JdbcTemplate(source);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
            createReliableTables(jdbc);
            jdbc.execute("CREATE TABLE effects (target VARCHAR(128) PRIMARY KEY, version "
                    + "BIGINT NOT NULL, actions INT NOT NULL)");
            var store = TestMybatis.reliableTasks(jdbc.getDataSource(), tx, JacksonDefaults.mapper());
            var event = new EventEnvelope<>("event-1", "Projection", 1, "test", "1", "2", Instant.now(), "body");
            assertThrows(IllegalStateException.class, () -> store.append("chat-test", event, 1));
            assertThrows(
                    IllegalStateException.class,
                    () -> tx.executeWithoutResult(s -> {
                        store.append("chat-test", event, 1);
                        throw new IllegalStateException("crashed before business commit");
                    }));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class));
            tx.executeWithoutResult(s -> {
                store.append("chat-test", event, 1);
                store.enumerate(event.eventId(), "project", List.of("a", "b", "c"), "page-1", true);
            });
            assertEquals(0, store.claim(10, Duration.ofSeconds(30), 2).size(), "old recovery generation is fenced");
            var claimed = store.claim(10, Duration.ofSeconds(30), 1);
            assertEquals(3, claimed.size());
            assertTrue(store.claim(10, Duration.ofSeconds(30), 1).isEmpty());
            // Process dies after send and before ACK; reclaim expired claims from durable source.
            jdbc.update("UPDATE business_task SET next_attempt_at=UTC_TIMESTAMP(3)");
            var replayed = store.claim(10, Duration.ofSeconds(30), 1);
            assertEquals(3, replayed.size());
            // The first claim's late result changes nothing: the replay owns the tasks now.
            store.sent(claimed.getFirst());
            assertEquals(
                    "RUNNING",
                    jdbc.queryForObject(
                            "SELECT state FROM business_task WHERE task_id=?",
                            String.class,
                            claimed.getFirst().taskId()));
            var first = replayed.getFirst();
            assertThrows(
                    IllegalStateException.class,
                    () -> store.consume("projection", first.eventId(), first.target(), () -> {
                        jdbc.update("INSERT INTO effects VALUES (?,2,1)", first.target());
                        throw new IllegalStateException("effect rollback");
                    }));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM effects", Integer.class));
            assertTrue(store.consume(
                    "projection",
                    first.eventId(),
                    first.target(),
                    () -> jdbc.update("INSERT INTO effects VALUES (?,2,1)", first.target())));
            assertFalse(store.consume(
                    "projection", first.eventId(), first.target(), () -> fail("lost ACK must not repeat effect")));
            // An old projection cannot regress state, but an independent action still executes.
            store.consume(
                    "projection",
                    "older-event",
                    first.target(),
                    () -> jdbc.update("UPDATE effects SET version=1 WHERE target=? AND version<1", first.target()));
            store.consume(
                    "notification",
                    "older-event",
                    first.target(),
                    () -> jdbc.update("UPDATE effects SET actions=actions+1 WHERE target=?", first.target()));
            assertEquals(2, jdbc.queryForObject("SELECT version FROM effects", Integer.class));
            assertEquals(2, jdbc.queryForObject("SELECT actions FROM effects", Integer.class));
            tx.executeWithoutResult(s -> store.receipt(first.taskId()));
            assertEquals(2, store.pendingCount());
            assertEquals(0, store.cleanCompletedBefore(Instant.now().plusSeconds(1), 1));
            for (var task : replayed.subList(1, 3)) {
                store.sent(task); // the broker accepted the message, which delivers it
            }
            assertEquals(0, store.pendingCount());
            assertTrue(store.claim(10, Duration.ofSeconds(30), 1).isEmpty(), "a delivered task is not sent again");
            assertEquals(1, store.cleanCompletedBefore(Instant.now().plusSeconds(1), 1));
            assertEquals(0, store.pendingCount());
            assertEquals(
                    3,
                    jdbc.queryForObject("SELECT COUNT(*) FROM consumed_event", Integer.class),
                    "destination ledgers are not blindly deleted by producer cleanup");
        }
    }

    @Test
    void enumeratedAppendsDeliverEveryCommittedEventOnceAndNothingOfARollback() throws Exception {
        DockerRequirement.check();
        try (var mysql = IntegrationContainers.mysql()) {
            mysql.start();
            var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            var jdbc = new JdbcTemplate(source);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
            createReliableTables(jdbc);
            var store = TestMybatis.reliableTasks(jdbc.getDataSource(), tx, JacksonDefaults.mapper());
            var first = new EventEnvelope<>("event-a", "Accepted", 1, "request", "1", "2", Instant.now(), "a");
            var second = new EventEnvelope<>("event-b", "Added", 1, "user", "2", "3", Instant.now(), "b");
            var targets = List.of("chat", "search");
            assertThrows(
                    IllegalStateException.class,
                    () -> store.appendEnumerated("topic", List.of(first, second), "project", targets, 1));
            assertThrows(
                    IllegalStateException.class,
                    () -> tx.executeWithoutResult(s -> {
                        store.appendEnumerated("topic", List.of(first, second), "project", targets, 1);
                        throw new IllegalStateException("crashed before business commit");
                    }));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class));
            assertEquals(0, store.pendingCount(), "a rolled back change sends nothing");

            // The redo after the crash commits the same events once.
            tx.executeWithoutResult(
                    s -> store.appendEnumerated("topic", List.of(first, second), "project", targets, 1));
            assertEquals(
                    2,
                    jdbc.queryForObject(
                            "SELECT COUNT(*) FROM outbox_event"
                                    + " WHERE enumeration_complete AND enumeration_cursor IS NULL",
                            Integer.class));
            assertThrows(
                    DuplicateKeyException.class,
                    () -> tx.executeWithoutResult(
                            s -> store.appendEnumerated("topic", List.of(second), "project", targets, 1)),
                    "replaying a committed change cannot add a second copy of its event");
            assertEquals(4, store.pendingCount());

            var claimed = store.claim(10, Duration.ofSeconds(30), 1);
            assertEquals(4, claimed.size());
            assertEquals(
                    List.of("event-a/chat", "event-a/search", "event-b/chat", "event-b/search"),
                    claimed.stream()
                            .map(d -> d.eventId() + "/" + d.target())
                            .sorted()
                            .toList());
            assertTrue(claimed.stream()
                    .allMatch(d -> d.topic().equals("topic") && d.purpose().equals("project")));
            assertEquals(
                    "b",
                    JacksonDefaults.mapper()
                            .readTree(claimed.stream()
                                    .filter(d -> d.eventId().equals("event-b"))
                                    .findFirst()
                                    .orElseThrow()
                                    .payload())
                            .get("data")
                            .asText());

            // A sender that dies after the claim leaves the same tasks to the next claim, not new ones.
            jdbc.update("UPDATE business_task SET next_attempt_at=UTC_TIMESTAMP(3)");
            var replayed = store.claim(10, Duration.ofSeconds(30), 1);
            assertEquals(
                    claimed.stream()
                            .map(ReliableTasks.Delivery::taskId)
                            .sorted()
                            .toList(),
                    replayed.stream()
                            .map(ReliableTasks.Delivery::taskId)
                            .sorted()
                            .toList());

            tx.executeWithoutResult(s -> replayed.forEach(t -> store.receipt(t.taskId())));
            assertEquals(0, store.pendingCount());
            assertEquals(
                    2,
                    store.cleanCompletedBefore(Instant.now().plusSeconds(1), 1),
                    "events appended as enumerated are cleaned once every target completed");
            tx.executeWithoutResult(s -> store.appendEnumerated("topic", List.of(), "project", targets, 1));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class));
        }
    }

    @Test
    void claimedTasksAreSentSideBySideAndOnlyTheFailedOneIsRetried() throws Exception {
        DockerRequirement.check();
        try (var mysql = IntegrationContainers.mysql()) {
            mysql.start();
            var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            var jdbc = new JdbcTemplate(source);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
            createReliableTables(jdbc);
            var store = TestMybatis.reliableTasks(jdbc.getDataSource(), tx, JacksonDefaults.mapper());
            var accepted = new EventEnvelope<>(
                    "event-accepted", "FriendRequestAccepted", 1, "request", "1", "2", Instant.now(), "a");
            var added = new EventEnvelope<>("event-added", "FriendAdded", 1, "user", "2", "3", Instant.now(), "b");
            tx.executeWithoutResult(s -> store.appendEnumerated(
                    "user-events", List.of(accepted, added), "chat-account", List.of("chat"), 1));

            var broker = new SideBySideBroker(2, "event-added");
            var dispatcher = new ReliableTaskDispatcher(
                    store,
                    new RocketMqSender(ClientServiceProvider.loadService(), broker.producer()),
                    new SimpleMeterRegistry(),
                    1);
            assertEquals(1, dispatcher.dispatchOnce(10), "only the rejected send counts as failed");
            assertEquals(List.of("event-accepted"), broker.stored());
            assertEquals(
                    "COMPLETED",
                    jdbc.queryForObject(
                            "SELECT state FROM business_task WHERE event_id='event-accepted'", String.class),
                    "the broker's acceptance delivers the event");
            assertTrue(secondsUntilNextAttempt(jdbc, "event-added") <= 2, "the rejected event is retried soon");

            Instant deadline = Instant.now().plusSeconds(10);
            while (broker.stored().size() < 2 && Instant.now().isBefore(deadline)) {
                Thread.sleep(200);
                dispatcher.dispatchOnce(10);
            }
            assertEquals(
                    List.of("event-accepted", "event-added"),
                    broker.stored(),
                    "the retry sends the rejected event and does not repeat the one already sent");
            assertEquals(0, store.pendingCount(), "accepted sends need no receipt");
        }
    }

    private static long secondsUntilNextAttempt(JdbcTemplate jdbc, String eventId) {
        return jdbc.queryForObject(
                "SELECT TIMESTAMPDIFF(SECOND, UTC_TIMESTAMP(3), next_attempt_at) FROM business_task WHERE event_id=?",
                Long.class,
                eventId);
    }

    /**
     * Completes no send until {@code together} sends have started, so sending one at a time fails; rejects the
     * first send of {@code rejectOnce}.
     */
    private static final class SideBySideBroker {
        private final CountDownLatch started;
        private final String rejectOnce;
        private final List<String> stored = new CopyOnWriteArrayList<>();
        private final AtomicBoolean rejected = new AtomicBoolean();

        SideBySideBroker(int together, String rejectOnce) {
            this.started = new CountDownLatch(together);
            this.rejectOnce = rejectOnce;
        }

        List<String> stored() {
            return stored.stream().sorted().toList();
        }

        Producer producer() {
            return (Producer) Proxy.newProxyInstance(
                    Producer.class.getClassLoader(), new Class<?>[] {Producer.class}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "sendAsync" -> {
                                return sendAsync((Message) args[0]);
                            }
                            case "close" -> {
                                return null;
                            }
                            default -> throw new UnsupportedOperationException(method.getName());
                        }
                    });
        }

        private CompletableFuture<Object> sendAsync(Message message) {
            started.countDown();
            String eventId = JacksonDefaults.mapper()
                    .readTree(StandardCharsets.UTF_8.decode(message.getBody()).toString())
                    .get("eventId")
                    .asText();
            return CompletableFuture.supplyAsync(
                    () -> {
                        try {
                            if (!started.await(5, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("sends were not started side by side");
                            }
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(interrupted);
                        }
                        if (eventId.equals(rejectOnce) && rejected.compareAndSet(false, true)) {
                            throw new IllegalStateException("broker rejected " + eventId);
                        }
                        stored.add(eventId);
                        return null;
                    },
                    Executors.newVirtualThreadPerTaskExecutor());
        }
    }

    private static void createReliableTables(JdbcTemplate jdbc) throws Exception {
        // Only the reliable-event tables; the shared test database may already hold other services' tables.
        for (String sql : Files.readString(Path.of("../sql/user.sql")).split(";")) {
            if (sql.matches("(?s).*CREATE TABLE (outbox_event|business_task|consumed_event) .*")) {
                jdbc.execute(sql);
            }
        }
    }
}
