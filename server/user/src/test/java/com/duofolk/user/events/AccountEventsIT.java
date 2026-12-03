package com.duofolk.user.events;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.mq.RocketMqClients;
import com.duofolk.common.mq.RocketMqProperties;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestMybatis;
import com.duofolk.common.test.TestSchema;
import com.duofolk.user.UserTestSupport;
import com.duofolk.user.events.dto.EventReceiptRequest;
import com.duofolk.user.search.SearchEventConsumer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.StaticSessionCredentialsProvider;
import org.apache.rocketmq.client.apis.consumer.FilterExpression;
import org.apache.rocketmq.client.apis.consumer.FilterExpressionType;
import org.apache.rocketmq.client.apis.consumer.SimpleConsumer;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountEventsIT {
    @Test
    void committedAccountEventsRecoverThroughMqAndAreDeliveredOnceTheBrokerAcceptsThem() throws Exception {
        DockerRequirement.check();
        try (var mysql = IntegrationContainers.mysql().withDatabaseName("account_events");
                var broker = IntegrationContainers.rocketMq()) {
            mysql.start();
            broker.start();
            var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            TestSchema.apply(source, "user");
            var jdbc = new JdbcTemplate(source);
            var manager = new DataSourceTransactionManager(source);
            var tx = new TransactionTemplate(manager);
            var events = new UserEvents(
                    TestMybatis.reliableTasks(jdbc.getDataSource(), tx, JacksonDefaults.mapper()), 7, "user-events");
            assertThrows(
                    IllegalStateException.class,
                    () -> events.emit("UserRegistered", "user", 42, 1, Map.of("userId", "42")));
            assertThrows(
                    IllegalStateException.class,
                    () -> tx.executeWithoutResult(s -> {
                        events.emit("UserRegistered", "user", 41, 1, Map.of("userId", "41"));
                        throw new IllegalStateException("rollback");
                    }));
            assertEquals(0, events.tasks().pendingCount());
            String eventId = tx.execute(s -> events.emit("UserRegistered", "user", 42, 1, Map.of("userId", "42")));
            assertEquals(1, events.tasks().pendingCount());
            var unavailable = new RocketMqClients(new RocketMqProperties(
                    "", false, null, null, Duration.ofSeconds(3), Map.of("account-events", "user-events"), Map.of()));
            try (var publisher = new AccountEventPublisher(events, unavailable, new SimpleMeterRegistry(), 7)) {
                publisher.publish();
            }
            assertEquals(1, events.tasks().pendingCount(), "An unavailable broker cannot erase the committed event");
            var result = broker.execInContainer(
                    "sh",
                    "mqadmin",
                    "updateTopic",
                    "-n",
                    "localhost:9876",
                    "-b",
                    "localhost:10911",
                    "-t",
                    "user-events",
                    "-a",
                    "+message.type=NORMAL");
            assertTrue(result.getStdout().contains("success"), result.getStdout() + result.getStderr());
            Instant routeDeadline = Instant.now().plusSeconds(30);
            boolean routed = false;
            while (Instant.now().isBefore(routeDeadline)) {
                var route = broker.execInContainer(
                        "sh", "mqadmin", "topicRoute", "-n", "localhost:9876", "-t", "user-events");
                if (route.getStdout().contains("brokerName")) {
                    routed = true;
                    break;
                }
                Thread.sleep(500);
            }
            assertTrue(routed, "The broker topic must be visible in the name server before a client starts");
            String endpoint = broker.getHost() + ":" + broker.getFirstMappedPort();
            var rocketMq = new RocketMqClients(new RocketMqProperties(
                    endpoint,
                    false,
                    "integration-access",
                    "integration-secret",
                    Duration.ofSeconds(3),
                    Map.of("account-events", "user-events"),
                    Map.of()));
            var provider = ClientServiceProvider.loadService();
            var config = ClientConfiguration.newBuilder()
                    .setEndpoints(endpoint)
                    .enableSsl(false)
                    .setRequestTimeout(Duration.ofSeconds(10))
                    .setCredentialProvider(
                            new StaticSessionCredentialsProvider("integration-access", "integration-secret"))
                    .build();
            try (var consumer = provider.newSimpleConsumerBuilder()
                            .setClientConfiguration(config)
                            .setConsumerGroup("account-test")
                            .setAwaitDuration(Duration.ofSeconds(2))
                            .setSubscriptionExpressions(
                                    Map.of("user-events", new FilterExpression("*", FilterExpressionType.TAG)))
                            .build();
                    var publisher = new AccountEventPublisher(events, rocketMq, new SimpleMeterRegistry(), 7)) {
                publisher.publish();
                var first = receive(consumer);
                assertEquals(
                        eventId,
                        JacksonDefaults.mapper()
                                .readTree(StandardCharsets.UTF_8
                                        .decode(first.getBody())
                                        .toString())
                                .get("eventId")
                                .asText());
                assertEquals("7", first.getProperties().get("recoveryGeneration"));
                consumer.ack(first);
                assertEquals(0, events.tasks().pendingCount(), "the broker's acceptance delivers the event");
                assertEquals(
                        "COMPLETED",
                        jdbc.queryForObject(
                                "SELECT state FROM business_task WHERE task_id=?",
                                String.class,
                                first.getProperties().get("taskId")));
                var db = new UserTestSupport(jdbc);
                var receipts = new AccountEventReceipts(db.operations);
                var receipt = new EventReceiptRequest(first.getProperties().get("taskId"), eventId, 7);
                assertThrows(
                        ApiException.class,
                        () -> tx.executeWithoutResult(s -> receipts.receipt(receipt, caller("gateway"))));
                assertThrows(
                        ApiException.class,
                        () -> tx.executeWithoutResult(s -> receipts.receipt(
                                new EventReceiptRequest(receipt.taskId(), eventId, 6), caller("chat"))));
                assertEquals(
                        "INVALID_ARGUMENT",
                        assertThrows(
                                        ApiException.class,
                                        () -> tx.executeWithoutResult(s -> receipts.receipt(receipt, caller("chat"))))
                                .error()
                                .name(),
                        "only an Agent cleanup has a receipt");
            }
            searchConsumerClosesDuringALongPoll(endpoint);
        }
    }

    private static void searchConsumerClosesDuringALongPoll(String endpoint) throws Exception {
        var await = Duration.ofSeconds(15);
        var rocketMq = new RocketMqClients(new RocketMqProperties(
                endpoint,
                false,
                "integration-access",
                "integration-secret",
                Duration.ofSeconds(3),
                Map.of(),
                Map.of(
                        "search",
                        new RocketMqProperties.Consumer(
                                "user-search",
                                "user-events",
                                await.plusSeconds(5),
                                await,
                                Duration.ofSeconds(30),
                                10))));
        var consumer = new SearchEventConsumer(null, rocketMq);
        var closing = new AtomicBoolean();
        // Runs until the poll in progress is a broker wait; an event received first fails without a search.
        var polling = Thread.ofPlatform().name("search-poll").start(() -> {
            while (!closing.get()) {
                consumer.poll();
            }
        });
        Instant deadline = Instant.now().plusSeconds(30);
        while (Arrays.stream(polling.getStackTrace())
                .noneMatch(frame -> frame.getMethodName().equals("receive")
                        && frame.getClassName().endsWith("RocketMqConsumer"))) {
            assertTrue(Instant.now().isBefore(deadline), "the search consumer did not start a long poll");
            Thread.sleep(100);
        }
        Thread.sleep(1_000);
        long started = System.nanoTime();
        closing.set(true);
        consumer.close();
        assertTrue(polling.join(Duration.ofSeconds(2)), "the poll in progress ends with close");
        long millis = (System.nanoTime() - started) / 1_000_000;
        assertTrue(millis < 2_000, "close took " + millis + " ms during a 15 s broker wait");
        consumer.poll();
        assertTrue(
                (System.nanoTime() - started) / 1_000_000 < 2_500, "a scheduled run after close does not poll again");
    }

    private static MessageView receive(SimpleConsumer consumer) throws Exception {
        Instant end = Instant.now().plusSeconds(20);
        while (Instant.now().isBefore(end)) {
            var messages = consumer.receive(1, Duration.ofSeconds(15));
            if (!messages.isEmpty()) {
                return messages.getFirst();
            }
        }
        throw new AssertionError("Account event did not arrive");
    }

    private static HttpServletRequest caller(String caller) {
        return (HttpServletRequest) Proxy.newProxyInstance(
                AccountEventsIT.class.getClassLoader(),
                new Class[] {HttpServletRequest.class},
                (proxy, method, args) -> method.getName().equals("getHeader") ? caller : null);
    }
}
