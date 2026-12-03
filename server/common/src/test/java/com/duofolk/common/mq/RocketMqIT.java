package com.duofolk.common.mq;

import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.StaticSessionCredentialsProvider;
import org.apache.rocketmq.client.apis.consumer.FilterExpression;
import org.apache.rocketmq.client.apis.consumer.FilterExpressionType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RocketMqIT {
    @Test
    void ordinaryFifoAndDelayedMessagesReachTheBroker() throws Exception {
        DockerRequirement.check();
        try (var broker = IntegrationContainers.rocketMq()) {
            broker.start();
            for (var entry : Map.of("test-normal", "NORMAL", "test-fifo", "FIFO", "test-delay", "DELAY")
                    .entrySet()) {
                var result = broker.execInContainer(
                        "sh",
                        "mqadmin",
                        "updateTopic",
                        "-n",
                        "localhost:9876",
                        "-b",
                        "localhost:10911",
                        "-t",
                        entry.getKey(),
                        "-a",
                        "+message.type=" + entry.getValue());
                assertEquals(0, result.getExitCode(), result.getStderr());
                assertTrue(result.getStdout().contains("success"), result.getStdout() + result.getStderr());
            }
            var provider = ClientServiceProvider.loadService();
            var config = ClientConfiguration.newBuilder()
                    .setEndpoints(broker.getHost() + ":" + broker.getFirstMappedPort())
                    .setCredentialProvider(
                            new StaticSessionCredentialsProvider("integration-access", "integration-secret"))
                    .enableSsl(false)
                    .setRequestTimeout(Duration.ofSeconds(10))
                    .build();
            var unsigned = ClientConfiguration.newBuilder()
                    .setEndpoints(broker.getHost() + ":" + broker.getFirstMappedPort())
                    .enableSsl(false)
                    .setRequestTimeout(Duration.ofSeconds(2))
                    .build();
            assertThrows(Exception.class, () -> {
                try (var rejected = provider.newProducerBuilder()
                        .setClientConfiguration(unsigned)
                        .setTopics("test-normal")
                        .build()) {
                    new RocketMqSender(provider, rejected).send("test-normal", new byte[] {1}, null, null, Map.of());
                }
            });
            try (var producer = provider.newProducerBuilder()
                    .setClientConfiguration(config)
                    .setTopics("test-normal", "test-fifo", "test-delay")
                    .build()) {
                var sender = new RocketMqSender(provider, producer);
                for (String topic : List.of("test-normal", "test-fifo", "test-delay")) {
                    var properties = Map.of("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
                    try (var consumer = provider.newSimpleConsumerBuilder()
                            .setClientConfiguration(config)
                            .setConsumerGroup("group-" + topic)
                            .setAwaitDuration(Duration.ofSeconds(2))
                            .setSubscriptionExpressions(
                                    Map.of(topic, new FilterExpression("*", FilterExpressionType.TAG)))
                            .build()) {
                        Instant due = topic.equals("test-delay") ? Instant.now().plusSeconds(3) : null;
                        for (int i = 0; i < 2; i++) {
                            sender.send(
                                    topic,
                                    Integer.toString(i).getBytes(StandardCharsets.UTF_8),
                                    topic.equals("test-fifo") ? "same-aggregate" : null,
                                    due,
                                    properties);
                        }
                        List<String> received = new ArrayList<>();
                        Instant deadline = Instant.now().plusSeconds(30);
                        while (received.size() < 2 && Instant.now().isBefore(deadline)) {
                            for (var message : consumer.receive(2, Duration.ofSeconds(15))) {
                                if (due != null) {
                                    assertFalse(Instant.now().isBefore(due.minusMillis(100)));
                                }
                                received.add(StandardCharsets.UTF_8
                                        .decode(message.getBody())
                                        .toString());
                                assertEquals(
                                        properties.get("traceparent"),
                                        message.getProperties().get("traceparent"));
                                consumer.ack(message);
                            }
                        }
                        assertEquals(2, received.size());
                        if (topic.equals("test-fifo")) {
                            assertEquals(List.of("0", "1"), received);
                        }
                    }
                }
            }
        }
    }
}
