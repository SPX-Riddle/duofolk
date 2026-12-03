package com.duofolk.chat.connection;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Permanent Q4 regressions. The parent lifecycle suite is not inherited. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RenewalCompensationIT {
    private final ConnectionLifecycleIT fixture = new ConnectionLifecycleIT();

    @BeforeAll
    void startFixture() throws Exception {
        fixture.start();
    }

    @AfterAll
    void stopFixture() {
        fixture.stop();
    }

    @BeforeEach
    void prepare() {
        fixture.reset();
    }

    @Test
    void renewalReplyLossAfterDisconnectIsCompensated() throws Exception {
        var routes = new LossyRenewal(TestRoutes.connect(fixture.redisUrl));
        var appFixture = fixture.fixture(routes);
        try (var app = appFixture.start()) {
            var listener = new ConnectionLifecycleIT.Listener();
            var socket = ConnectionLifecycleIT.open(app.port(), "/ws/agent/v1?ticket=q4-renew", listener);
            socket.sendText(fixture.hello, true).join();
            assertTrue(listener.next().contains("welcome"));
            routes.arm();
            renew(app);
            assertTrue(routes.entered.await(5, TimeUnit.SECONDS));
            socket.abort();
            assertTrue(ConnectionLifecycleIT.waitFor(
                    () -> app.connectionCount() == 0
                            && routes.routes(3).isEmpty()
                            && fixture.agentConnectionCount() == 0
                            && ConnectionLifecycleIT.pendingCleanups(app) == 0,
                    5));
            routes.release.countDown();
            assertTrue(routes.finished.await(5, TimeUnit.SECONDS));
            assertTrue(ConnectionLifecycleIT.waitFor(
                    () -> routes.routes(3).isEmpty() && ConnectionLifecycleIT.pendingCleanups(app) == 0, 5));
        } finally {
            routes.release.countDown();
        }
    }

    @Test
    void renewalPublishFailureAfterDisconnectIsCompensated() throws Exception {
        var routes = new LossyRenewal(TestRoutes.connect(fixture.redisUrl));
        routes.failPublish = true;
        var appFixture = fixture.fixture(routes);
        try (var app = appFixture.start()) {
            var listener = new ConnectionLifecycleIT.Listener();
            var socket = ConnectionLifecycleIT.open(app.port(), "/ws/agent/v1?ticket=q4-publish", listener);
            socket.sendText(fixture.hello, true).join();
            assertTrue(listener.next().contains("welcome"));
            routes.arm();
            renew(app);
            assertTrue(routes.entered.await(5, TimeUnit.SECONDS));
            socket.abort();
            assertTrue(ConnectionLifecycleIT.waitFor(() -> app.connectionCount() == 0, 5));
            routes.release.countDown();
            assertTrue(ConnectionLifecycleIT.waitFor(() -> routes.routes(3).isEmpty(), 5));
        } finally {
            routes.release.countDown();
        }
    }

    @Test
    void cleanupRetryAfterRenewalSurvivesReplacement() throws Exception {
        var routes = new LossyRenewal(TestRoutes.connect(fixture.redisUrl));
        var appFixture = fixture.fixture(routes);
        appFixture.events.failDisconnectOnce = true;
        try (var app = appFixture.start()) {
            var firstListener = new ConnectionLifecycleIT.Listener();
            var first = ConnectionLifecycleIT.open(app.port(), "/ws/agent/v1?ticket=q4-old", firstListener);
            first.sendText(fixture.hello, true).join();
            assertTrue(firstListener.next().contains("welcome"));
            String firstId = fixture.jdbc.queryForObject(
                    "SELECT connection_id FROM agent_connection WHERE agent_id=3", String.class);
            first.abort();
            assertTrue(ConnectionLifecycleIT.waitFor(() -> ConnectionLifecycleIT.cleanupFailures(app) >= 1, 5));
            var secondListener = new ConnectionLifecycleIT.Listener();
            var second = ConnectionLifecycleIT.open(app.port(), "/ws/agent/v1?ticket=q4-new", secondListener);
            second.sendText(fixture.hello, true).join();
            assertTrue(secondListener.next().contains("welcome"));
            String secondId = fixture.jdbc.queryForObject(
                    "SELECT connection_id FROM agent_connection WHERE agent_id=3", String.class);
            assertNotEquals(firstId, secondId);
            assertEquals(List.of(secondId), fixture.routeIds(appFixture));
            second.abort();
        }
    }

    @Test
    void slowCleanupsRemainInsideShutdownBudget() throws Exception {
        var routes = new SlowRemove(TestRoutes.connect(fixture.redisUrl), 3, 2_000);
        var appFixture = fixture.fixture(routes);
        var app = appFixture.start();
        try {
            for (int i = 0; i < 3; i++) {
                var listener = new ConnectionLifecycleIT.Listener();
                var socket = ConnectionLifecycleIT.open(app.port(), "/ws/agent/v1?ticket=q4-slow-" + i, listener);
                socket.sendText(fixture.hello, true).join();
                assertTrue(listener.next().contains("welcome"));
                socket.abort();
            }
            assertTrue(ConnectionLifecycleIT.waitFor(() -> ConnectionLifecycleIT.pendingCleanups(app) >= 1, 5));
            long started = System.nanoTime();
            app.close();
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(elapsed < 70_000, "shutdown elapsed " + elapsed);
        } finally {
            app.close();
        }
    }

    private static void renew(Object app) throws Exception {
        var method = app.getClass().getDeclaredMethod("renew");
        method.setAccessible(true);
        method.invoke(app);
    }

    static final class LossyRenewal implements ConnectionRoutes {
        final ConnectionRoutes delegate;
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(1);
        volatile boolean armed;
        volatile boolean failPublish;

        LossyRenewal(ConnectionRoutes delegate) {
            this.delegate = delegate;
        }

        void arm() {
            armed = true;
        }

        public void start(String replica, Consumer<String> receiver) {
            delegate.start(replica, receiver);
        }

        public List<Route> register(ConnectionContext context) {
            if (!armed) {
                return delegate.register(context);
            }
            armed = false;
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("renewal pause timed out");
                }
                delegate.register(context);
                throw new IllegalStateException("renewal response lost");
            } catch (InterruptedException interrupted) {
                throw new IllegalStateException(interrupted);
            } finally {
                finished.countDown();
            }
        }

        public void remove(ConnectionContext context) {
            delegate.remove(context);
        }

        public List<Route> routes(long user) {
            return delegate.routes(user);
        }

        public void publish(String replica, String message) {
            if (failPublish) {
                failPublish = false;
                throw new IllegalStateException("renewal publish failed");
            }
            delegate.publish(replica, message);
        }

        public void renew(String replica) {
            delegate.renew(replica);
        }

        public void close() {
            delegate.close();
        }
    }

    static final class SlowRemove implements ConnectionRoutes {
        final ConnectionRoutes delegate;
        final AtomicInteger remaining;
        final long delayMillis;

        SlowRemove(ConnectionRoutes delegate, int count, long delayMillis) {
            this.delegate = delegate;
            this.remaining = new AtomicInteger(count);
            this.delayMillis = delayMillis;
        }

        public void start(String replica, Consumer<String> receiver) {
            delegate.start(replica, receiver);
        }

        public List<Route> register(ConnectionContext context) {
            return delegate.register(context);
        }

        public void remove(ConnectionContext context) {
            if (remaining.getAndDecrement() > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            delegate.remove(context);
        }

        public List<Route> routes(long user) {
            return delegate.routes(user);
        }

        public void publish(String replica, String message) {
            delegate.publish(replica, message);
        }

        public void renew(String replica) {
            delegate.renew(replica);
        }

        public void close() {
            delegate.close();
        }
    }
}
