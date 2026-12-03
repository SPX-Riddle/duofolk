package com.duofolk.user.search;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.mq.RocketMqClients;
import com.duofolk.common.mq.RocketMqConsumer;
import com.duofolk.user.UserSchedules;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/** MQ accelerates the same durable index receipt path; database scanning repairs broker loss. */
@Component
public class SearchEventConsumer implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(SearchEventConsumer.class);
    private final UserSearch search;
    private final RocketMqClients rocketMq;
    private RocketMqConsumer consumer;
    private volatile boolean closed;
    private volatile Thread polling;

    public SearchEventConsumer(UserSearch search, RocketMqClients rocketMq) {
        this.search = search;
        this.rocketMq = rocketMq;
    }

    @Scheduled(
            fixedDelay = UserSchedules.SEARCH_DELAY_MS,
            initialDelay = UserSchedules.SEARCH_INITIAL_DELAY_MS,
            scheduler = "userSearchConsumerScheduler")
    public synchronized void poll() {
        // Published before closed is read, so close() either sees this thread or this run sees closed.
        polling = Thread.currentThread();
        try {
            if (closed) {
                return;
            }
            if (consumer == null) {
                consumer = rocketMq.consumer("search");
            }
            // One batch is indexed together; each message is acknowledged on its own, the broker has no batch ack.
            var messages = consumer.receive();
            if (messages.isEmpty()) {
                return;
            }
            var eventIds = new ArrayList<String>();
            for (var message : messages) {
                var event = JacksonDefaults.mapper()
                        .readTree(
                                StandardCharsets.UTF_8.decode(message.getBody()).toString());
                eventIds.add(event.path("eventId").asText());
            }
            var done = search.consume(eventIds.stream().distinct().toList());
            for (int i = 0; i < messages.size(); i++) {
                if (done.contains(eventIds.get(i))) {
                    consumer.ack(messages.get(i));
                }
            }
        } catch (Exception unavailable) {
            if (!closed) {
                // The database scan in SearchSynchronizer indexes the same changes without MQ.
                LOG.warn("User search events could not be received", unavailable);
            }
        } finally {
            polling = null;
            if (closed) {
                Thread.interrupted();
            }
        }
    }

    /**
     * Interrupts a long poll in progress instead of waiting for the broker's wait to end. A message received but
     * not acknowledged is delivered again, and the database scan indexes the same change anyway. Also runs when the
     * context closes, because the scheduler then waits for the poll in progress before any bean is destroyed.
     */
    @Override
    @EventListener(ContextClosedEvent.class)
    public void close() throws Exception {
        closed = true;
        var current = polling;
        if (current != null) {
            current.interrupt();
        }
        synchronized (this) {
            if (consumer != null) {
                consumer.close();
                consumer = null;
            }
        }
    }
}
