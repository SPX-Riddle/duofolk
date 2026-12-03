package com.duofolk.common.mq;

import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.client.apis.consumer.SimpleConsumer;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;

/** A simple consumer with its configured batch size and invisible duration. */
public class RocketMqConsumer implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(RocketMqConsumer.class);
    private final SimpleConsumer consumer;
    private final RocketMqProperties.Consumer settings;

    RocketMqConsumer(SimpleConsumer consumer, RocketMqProperties.Consumer settings) {
        this.consumer = consumer;
        this.settings = settings;
    }

    /** Waits for one long poll; interrupting the calling thread ends the wait at once. */
    public List<MessageView> receive() throws ClientException {
        return consumer.receive(settings.batchSize(), settings.invisible());
    }

    public void ack(MessageView message) throws ClientException {
        consumer.ack(message);
    }

    /**
     * Returns at once and shuts the client down on its own thread: the shutdown waits for every call in flight, so
     * after an interrupted receive it would wait until the broker's wait ends. Messages that call returns are never
     * acknowledged and are delivered again after their invisible duration.
     */
    @Override
    public void close() {
        Thread.ofVirtual().name("rocketmq-consumer-close").start(() -> {
            try {
                consumer.close();
            } catch (IOException | RuntimeException failure) {
                LOG.debug("RocketMQ consumer did not close cleanly", failure);
            }
        });
    }
}
