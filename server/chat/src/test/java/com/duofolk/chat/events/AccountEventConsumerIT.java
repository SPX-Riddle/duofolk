package com.duofolk.chat.events;

import com.duofolk.common.mq.RocketMqClients;
import com.duofolk.common.mq.RocketMqProperties;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountEventConsumerIT {
    private static final String TOPIC = "user-events";

    @Test
    void stopInterruptsALongPollAndLeavesUnacknowledgedEventsToBeDeliveredAgain() throws Exception {
        DockerRequirement.check();
        try (var broker = IntegrationContainers.rocketMq()) {
            broker.start();
            createTopic(broker);
            // A broker wait much longer than the stop limit, so waiting it out would fail the test.
            var rocketMq = clients(broker, Duration.ofSeconds(15));

            var first = new RecordingWork(false);
            var consumer = new AccountEventConsumer(first, rocketMq, new SimpleMeterRegistry());
            consumer.start();
            awaitLongPoll();
            try (var sender = rocketMq.sender("account-events")) {
                sender.send(TOPIC, "unacknowledged".getBytes(StandardCharsets.UTF_8), null, null, Map.of());
            }
            assertEquals("unacknowledged", first.received.poll(20, TimeUnit.SECONDS));
            awaitLongPoll();

            long started = System.nanoTime();
            consumer.stop();
            long stopMillis = (System.nanoTime() - started) / 1_000_000;
            assertTrue(stopMillis < 2_000, "stop took " + stopMillis + " ms during a 15 s broker wait");
            var left = receiverThread();
            assertNull(left, () -> "the receiver thread is still in " + Arrays.toString(left.getStackTrace()));
            assertFalse(consumer.isRunning());

            var second = new RecordingWork(true);
            var restarted = new AccountEventConsumer(second, rocketMq, new SimpleMeterRegistry());
            restarted.start();
            try {
                assertEquals(
                        "unacknowledged",
                        second.received.poll(40, TimeUnit.SECONDS),
                        "the event the stopped consumer never acknowledged is delivered again");
            } finally {
                restarted.stop();
            }
        }
    }

    private static RocketMqClients clients(GenericContainer<?> broker, Duration await) {
        return new RocketMqClients(new RocketMqProperties(
                broker.getHost() + ":" + broker.getFirstMappedPort(),
                false,
                "integration-access",
                "integration-secret",
                Duration.ofSeconds(3),
                Map.of("account-events", TOPIC),
                Map.of(
                        "account-events",
                        new RocketMqProperties.Consumer(
                                "chat-account-events",
                                TOPIC,
                                await.plusSeconds(5),
                                await,
                                Duration.ofSeconds(10),
                                20))));
    }

    private static void createTopic(GenericContainer<?> broker) throws Exception {
        var result = broker.execInContainer(
                "sh",
                "mqadmin",
                "updateTopic",
                "-n",
                "localhost:9876",
                "-b",
                "localhost:10911",
                "-t",
                TOPIC,
                "-a",
                "+message.type=NORMAL");
        assertTrue(result.getStdout().contains("success"), result.getStdout() + result.getStderr());
        Instant deadline = Instant.now().plusSeconds(30);
        while (Instant.now().isBefore(deadline)) {
            var route = broker.execInContainer("sh", "mqadmin", "topicRoute", "-n", "localhost:9876", "-t", TOPIC);
            if (route.getStdout().contains("brokerName")) {
                return;
            }
            Thread.sleep(500);
        }
        throw new AssertionError("The topic route did not appear");
    }

    /** Waits until the receiver thread is blocked inside the client's receive call. */
    private static void awaitLongPoll() throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(30);
        while (Instant.now().isBefore(deadline)) {
            var thread = receiverThread();
            if (thread != null
                    && thread.getState() == Thread.State.WAITING
                    && Arrays.stream(thread.getStackTrace())
                            .anyMatch(frame -> frame.getMethodName().equals("receive")
                                    && frame.getClassName().endsWith("RocketMqConsumer"))) {
                // Let the request reach the broker, so the poll in progress is a real broker wait.
                Thread.sleep(1_000);
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("The receiver did not start a long poll");
    }

    private static Thread receiverThread() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().equals("chat-account-events") && thread.isAlive())
                .findFirst()
                .orElse(null);
    }

    /** Records each received body; acknowledges it only when asked to, as if storing it had not finished. */
    private static final class RecordingWork extends AccountEventWork {
        private final boolean acknowledge;
        private final LinkedBlockingQueue<String> received = new LinkedBlockingQueue<>();

        RecordingWork(boolean acknowledge) {
            super(null, null, new SimpleMeterRegistry());
            this.acknowledge = acknowledge;
        }

        @Override
        public void receive(String body, Map<String, String> properties, Acknowledgement acknowledgement) {
            assertNotNull(properties);
            received.add(body);
            if (acknowledge) {
                try {
                    acknowledgement.run();
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            }
        }
    }
}
