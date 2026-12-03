package com.duofolk.chat.events;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

@Component
public class AccountEventWork implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(AccountEventWork.class);
    private static final long CLOSE_WAIT_SECONDS = 10;
    private final AccountEventHandler handler;
    private final AccountLifecycleEffects lifecycle;
    private final MeterRegistry metrics;
    /** One virtual thread per received event, so an event never waits behind another one. */
    private final ExecutorService immediate = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("chat-account-event-", 0).factory());

    public AccountEventWork(AccountEventHandler handler, AccountLifecycleEffects lifecycle, MeterRegistry metrics) {
        this.handler = handler;
        this.lifecycle = lifecycle;
        this.metrics = metrics;
    }

    /** Confirms a received message to the broker. */
    @FunctionalInterface
    public interface Acknowledgement {
        void run() throws Exception;
    }

    /**
     * Applies a received event and acknowledges it once its transaction committed, on the event's own virtual
     * thread, so events received together do not wait for one another. An event that failed stays unacknowledged
     * and the broker delivers it again. A cleanup the event opened then continues on the same thread; the
     * lifecycle scan finishes it if this process stops first.
     */
    public void receive(String body, Map<String, String> properties, Acknowledgement acknowledgement) {
        submit(() -> {
            String cleanup;
            try {
                cleanup = handler.handle(body, properties);
                acknowledgement.run();
            } catch (Exception failure) {
                LOG.warn(
                        "Account event {} was not applied and will be delivered again",
                        properties.get("taskId"),
                        failure);
                metrics.counter("chat.account.events.failures", "stage", "apply")
                        .increment();
                return;
            }
            if (cleanup != null) {
                lifecycle.processSafely(cleanup);
            }
        });
    }

    private void submit(Runnable work) {
        try {
            immediate.execute(work);
        } catch (RejectedExecutionException stopping) {
            // Shutting down: the unacknowledged message is delivered again.
        }
    }

    @Override
    public void close() throws InterruptedException {
        immediate.shutdown();
        if (!immediate.awaitTermination(CLOSE_WAIT_SECONDS, TimeUnit.SECONDS)) {
            immediate.shutdownNow();
        }
    }
}
