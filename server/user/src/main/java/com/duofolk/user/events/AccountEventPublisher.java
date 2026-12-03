package com.duofolk.user.events;

import com.duofolk.common.mq.ReliableTaskDispatcher;
import com.duofolk.common.mq.RocketMqClients;
import com.duofolk.common.mq.RocketMqSender;
import com.duofolk.user.UserSchedules;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

/** Reconnects lazily; unavailable MQ must not prevent account transactions from committing. */
@Component
public class AccountEventPublisher implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(AccountEventPublisher.class);
    private static final int BATCH = 10;

    private final UserEvents events;
    private final RocketMqClients rocketMq;
    private final long recoveryGeneration;
    private final MeterRegistry metrics;
    private final AtomicBoolean woken = new AtomicBoolean();
    private RocketMqSender sender;
    private ReliableTaskDispatcher dispatcher;

    public AccountEventPublisher(
            UserEvents events,
            RocketMqClients rocketMq,
            MeterRegistry metrics,
            @Value("${duofolk.recovery-generation}") long recoveryGeneration) {
        this.events = events;
        this.rocketMq = rocketMq;
        this.metrics = metrics;
        this.recoveryGeneration = recoveryGeneration;
    }

    @Scheduled(
            fixedDelay = UserSchedules.ACCOUNT_EVENTS_DELAY_MS,
            initialDelay = UserSchedules.ACCOUNT_EVENTS_DELAY_MS,
            scheduler = "accountEventsScheduler")
    public synchronized void publish() {
        if (events.tasks().pendingCount() == 0) {
            return;
        }
        dispatch();
    }

    private synchronized void dispatch() {
        try {
            if (dispatcher == null) {
                sender = rocketMq.sender(UserEvents.TOPIC_KEY);
                dispatcher = new ReliableTaskDispatcher(events.tasks(), sender, metrics, recoveryGeneration);
            }
            if (dispatcher.dispatchOnce(BATCH) > 0) {
                // The client's channel backs off for up to minutes after a broker outage; a new one does not.
                disconnect();
            }
        } catch (Exception failure) {
            // Events stay in the outbox; the next run reconnects and sends them.
            LOG.warn("Account events could not reach RocketMQ", failure);
            metrics.counter("account.events.connection.failures").increment();
            disconnect();
        }
    }

    private void disconnect() {
        var previous = sender;
        sender = null;
        dispatcher = null;
        if (previous != null) {
            try {
                previous.close();
            } catch (Exception failure) {
                LOG.debug("Account event sender did not close cleanly", failure);
            }
        }
    }

    /**
     * Publishes on a virtual thread right after an outbox commit instead of on the next tick. The commit just
     * added a task, so the count is skipped. Commits close together share one run; a failure only logs, and the
     * scheduled run sends what is left.
     */
    public void publishSoon() {
        if (woken.compareAndSet(false, true)) {
            Thread.ofVirtual().name("account-events-publish").start(() -> {
                woken.set(false);
                dispatch();
            });
        }
    }

    @Override
    public synchronized void close() throws Exception {
        if (sender != null) {
            sender.close();
        }
    }
}
