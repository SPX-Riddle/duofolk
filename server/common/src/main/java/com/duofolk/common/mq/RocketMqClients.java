package com.duofolk.common.mq;

import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.consumer.FilterExpression;
import org.apache.rocketmq.client.apis.consumer.FilterExpressionType;
import org.apache.rocketmq.client.apis.producer.Producer;

import java.util.Arrays;
import java.util.Map;

/** Creates producers and consumers from {@code duofolk.rocketmq.*}; callers create them lazily and reconnect. */
public class RocketMqClients {
    private final RocketMqProperties properties;
    private final ClientServiceProvider provider = ClientServiceProvider.loadService();

    public RocketMqClients(RocketMqProperties properties) {
        this.properties = properties;
    }

    public String topic(String name) {
        return properties.topic(name);
    }

    /** A producer for the named topics, with a sender that builds messages for it. */
    public RocketMqSender sender(String... topicNames) throws ClientException {
        var topics = Arrays.stream(topicNames).map(properties::topic).toArray(String[]::new);
        Producer producer = provider.newProducerBuilder()
                .setClientConfiguration(properties.clientConfiguration(properties.requestTimeout()))
                .setTopics(topics)
                .build();
        return new RocketMqSender(provider, producer);
    }

    /** A simple consumer that receives every tag of its topic. */
    public RocketMqConsumer consumer(String name) throws ClientException {
        var settings = properties.consumer(name);
        var consumer = provider.newSimpleConsumerBuilder()
                .setClientConfiguration(properties.clientConfiguration(settings.requestTimeout()))
                .setConsumerGroup(settings.group())
                .setAwaitDuration(settings.await())
                .setSubscriptionExpressions(
                        Map.of(settings.topic(), new FilterExpression("*", FilterExpressionType.TAG)))
                .build();
        return new RocketMqConsumer(consumer, settings);
    }
}
