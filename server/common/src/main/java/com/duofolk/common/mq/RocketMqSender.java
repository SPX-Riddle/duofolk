package com.duofolk.common.mq;

import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.producer.Producer;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Transport only; the caller retains durable tasks until business receipts arrive. */
public final class RocketMqSender implements AutoCloseable {
    private final ClientServiceProvider provider;
    private final Producer producer;

    public RocketMqSender(ClientServiceProvider provider, Producer producer) {
        this.provider = provider;
        this.producer = producer;
    }

    public void send(String topic, byte[] payload, String group, Instant deliverAt, Map<String, String> properties)
            throws ClientException {
        producer.send(message(topic, payload, group, deliverAt, properties));
    }

    /** Completes when the broker has stored the message, or exceptionally once the client gives up. */
    public CompletableFuture<Void> sendAsync(
            String topic, byte[] payload, String group, Instant deliverAt, Map<String, String> properties) {
        return producer.sendAsync(message(topic, payload, group, deliverAt, properties))
                .thenApply(receipt -> null);
    }

    private Message message(
            String topic, byte[] payload, String group, Instant deliverAt, Map<String, String> properties) {
        if (group != null && deliverAt != null) {
            throw new IllegalArgumentException("FIFO and delayed messages require separate topics");
        }
        var builder = provider.newMessageBuilder().setTopic(topic).setBody(payload);
        if (group != null) {
            builder.setMessageGroup(group);
        }
        if (deliverAt != null) {
            builder.setDeliveryTimestamp(deliverAt.toEpochMilli());
        }
        properties.forEach(builder::addProperty);
        return builder.build();
    }

    @Override
    public void close() throws IOException {
        producer.close();
    }
}
