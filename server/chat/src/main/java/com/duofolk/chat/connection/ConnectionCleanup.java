package com.duofolk.chat.connection;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Cleanup survives the peer. Each remote step is marked done only after the call
 * returns; a timeout after a successful write therefore retries the same
 * idempotent operation instead of assuming it did not happen.
 */
final class ConnectionCleanup {
    private static final Logger LOG = LoggerFactory.getLogger(ConnectionCleanup.class);
    final String id;
    final ConnectionContext context;
    final AtomicBoolean running = new AtomicBoolean();
    final AtomicInteger attempts = new AtomicInteger();
    volatile boolean routeDone;
    volatile boolean connectionDone;
    volatile long nextAttemptAt;
    volatile String lastError;

    private final ConnectionRoutes routes;
    private final ConnectionEvents events;
    private final Map<String, ConnectionCleanup> cleanups;
    private final LongAdder failures;

    ConnectionCleanup(
            ConnectionContext context,
            ConnectionRoutes routes,
            ConnectionEvents events,
            Map<String, ConnectionCleanup> cleanups,
            LongAdder failures) {
        this.id = context.id();
        this.context = context;
        this.routes = routes;
        this.events = events;
        this.cleanups = cleanups;
        this.failures = failures;
    }

    void run() {
        if (routeDone && connectionDone) {
            cleanups.remove(id, this);
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            if (!routeDone) {
                try {
                    routes.remove(context);
                    routeDone = true;
                } catch (RuntimeException failure) {
                    record(failure);
                }
            }
            if (!connectionDone) {
                try {
                    events.disconnected(context);
                    connectionDone = true;
                } catch (RuntimeException failure) {
                    record(failure);
                }
            }
            if (routeDone && connectionDone) {
                cleanups.remove(id, this);
            }
        } finally {
            running.set(false);
        }
    }

    private void record(RuntimeException failure) {
        LOG.warn("Connection cleanup will be retried", failure);
        attempts.incrementAndGet();
        failures.increment();
        lastError = failure.getClass().getSimpleName() + ": " + failure.getMessage();
        long delay = Math.min(30_000L, 200L << Math.min(attempts.get(), 7));
        nextAttemptAt = System.currentTimeMillis() + delay;
    }

    boolean due(long now) {
        return !(routeDone && connectionDone) && now >= nextAttemptAt;
    }
}
