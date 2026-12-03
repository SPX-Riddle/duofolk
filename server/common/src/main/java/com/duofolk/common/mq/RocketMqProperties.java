package com.duofolk.common.mq;

import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.StaticSessionCredentialsProvider;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Map;

/**
 * RocketMQ proxy connection, topics and consumers ({@code duofolk.rocketmq.*}).
 *
 * <p>{@code topics} maps the name the code uses to the broker topic; {@code consumers} holds the
 * group and receive settings of each consumer by the name the code uses.
 */
@ConfigurationProperties("duofolk.rocketmq")
public record RocketMqProperties(
        String endpoints,
        boolean ssl,
        String accessKey,
        String secretKey,
        Duration requestTimeout,
        Map<String, String> topics,
        Map<String, Consumer> consumers) {
    public RocketMqProperties {
        topics = topics == null ? Map.of() : Map.copyOf(topics);
        consumers = consumers == null ? Map.of() : Map.copyOf(consumers);
    }

    /**
     * One simple consumer.
     *
     * @param await how long one receive call waits for messages on the broker
     * @param invisible how long a received message stays hidden from other consumers until it is acknowledged
     * @param batchSize the most messages one receive call returns
     */
    public record Consumer(
            String group, String topic, Duration requestTimeout, Duration await, Duration invisible, int batchSize) {}

    public String topic(String name) {
        String topic = topics.get(name);
        if (topic == null || topic.isBlank()) {
            throw new IllegalStateException("duofolk.rocketmq.topics." + name + " must be set");
        }
        return topic;
    }

    public Consumer consumer(String name) {
        var consumer = consumers.get(name);
        if (consumer == null
                || consumer.group() == null
                || consumer.topic() == null
                || consumer.requestTimeout() == null
                || consumer.await() == null
                || consumer.invisible() == null
                || consumer.batchSize() < 1) {
            throw new IllegalStateException("duofolk.rocketmq.consumers." + name + " is incomplete");
        }
        return consumer;
    }

    ClientConfiguration clientConfiguration(Duration timeout) {
        if (endpoints == null || endpoints.isBlank()) {
            throw new IllegalStateException("duofolk.rocketmq.endpoints must be set");
        }
        if (timeout == null) {
            throw new IllegalStateException("duofolk.rocketmq.request-timeout must be set");
        }
        var builder = ClientConfiguration.newBuilder()
                .setEndpoints(endpoints)
                .enableSsl(ssl)
                .setRequestTimeout(timeout);
        if (accessKey != null && !accessKey.isBlank()) {
            if (secretKey == null || secretKey.isBlank()) {
                throw new IllegalStateException("duofolk.rocketmq.secret-key must be set");
            }
            builder.setCredentialProvider(new StaticSessionCredentialsProvider(accessKey, secretKey));
        }
        return builder.build();
    }

    @Override
    public String toString() {
        return "RocketMqProperties[endpoints=" + endpoints + ", ssl=" + ssl + ", topics=" + topics + "]";
    }
}
