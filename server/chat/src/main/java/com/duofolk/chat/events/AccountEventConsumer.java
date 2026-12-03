package com.duofolk.chat.events;

import com.duofolk.common.mq.RetryPolicy;
import com.duofolk.common.mq.RocketMqClients;
import com.duofolk.common.mq.RocketMqConsumer;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Receives account events on one dedicated thread: each long poll starts as soon as the previous one returns, and
 * every received event goes to {@link AccountEventWork#receive}, which applies it on its own thread.
 */
@Component
public class AccountEventConsumer implements SmartLifecycle {
    private static final Logger LOG = LoggerFactory.getLogger(AccountEventConsumer.class);
    private static final RetryPolicy RECONNECT =
            new RetryPolicy(Duration.ofSeconds(1), Duration.ofSeconds(10), Integer.MAX_VALUE);
    /** How long shutdown waits for the interrupted loop to exit; it normally takes milliseconds. */
    private static final Duration STOP_WAIT = Duration.ofMillis(1500);

    private final AccountEventWork work;
    private final RocketMqClients rocketMq;
    private final MeterRegistry metrics;
    private volatile boolean running;
    private Thread thread;
    private RocketMqConsumer consumer;

    public AccountEventConsumer(AccountEventWork work, RocketMqClients rocketMq, MeterRegistry metrics) {
        this.work = work;
        this.rocketMq = rocketMq;
        this.metrics = metrics;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        thread = Thread.ofPlatform().name("chat-account-events").start(this::receiveLoop);
    }

    private void receiveLoop() {
        int failures = 0;
        while (running) {
            try {
                poll();
                failures = 0;
            } catch (Exception failure) {
                if (!running) {
                    break;
                }
                // Messages not acknowledged yet are delivered again once their invisible time ends.
                // The client's channel backs off for up to minutes after a broker outage, so a new one is made.
                LOG.warn("Account events could not be received", failure);
                metrics.counter("chat.account.events.failures", "stage", "broker")
                        .increment();
                closeConsumer();
                pause(RECONNECT.delayFor(++failures));
            }
        }
        closeConsumer();
    }

    /** One long poll: returns when messages arrive or when the broker's wait ends; applying happens elsewhere. */
    private void poll() throws Exception {
        var current = consumer();
        for (var message : current.receive()) {
            work.receive(
                    StandardCharsets.UTF_8.decode(message.getBody()).toString(),
                    message.getProperties(),
                    () -> current.ack(message));
        }
    }

    private synchronized RocketMqConsumer consumer() throws Exception {
        if (consumer == null) {
            consumer = rocketMq.consumer("account-events");
        }
        return consumer;
    }

    private synchronized void closeConsumer() {
        if (consumer != null) {
            consumer.close();
            consumer = null;
        }
    }

    private void pause(Duration delay) {
        long until = System.nanoTime() + delay.toNanos();
        while (running && System.nanoTime() < until) {
            try {
                Thread.sleep(Math.min(200, Math.max(1, (until - System.nanoTime()) / 1_000_000)));
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Interrupts the long poll instead of waiting for the broker's wait to end: the receive returns at once and the
     * loop exits, leaving the client to shut down in the background. Events already handed to
     * {@link AccountEventWork} keep being applied on their own threads; a message that is not acknowledged is delivered
     * again once its invisible time ends.
     */
    @Override
    public void stop() {
        Thread current;
        synchronized (this) {
            running = false;
            current = thread;
            thread = null;
        }
        if (current == null) {
            return;
        }
        current.interrupt();
        try {
            if (!current.join(STOP_WAIT)) {
                LOG.warn("Account event receiver did not stop within {}", STOP_WAIT);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
