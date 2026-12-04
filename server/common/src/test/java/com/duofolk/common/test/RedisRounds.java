package com.duofolk.common.test;

import io.lettuce.core.RedisFuture;
import io.lettuce.core.cluster.api.async.RedisClusterAsyncCommands;
import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.event.command.CommandStartedEvent;
import org.springframework.data.redis.connection.RedisConnection;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Counts serial Redis dependencies, not response timing. Commands dispatched without waiting share a round,
 * even if Redis answers before the next dispatch; a synchronous command or an observed future ends that round.
 */
public final class RedisRounds implements CommandListener {
    private final AtomicLong rounds = new AtomicLong();
    private final ThreadLocal<Window> windows = ThreadLocal.withInitial(Window::new);
    private final ThreadLocal<Boolean> asynchronous = ThreadLocal.withInitial(() -> false);

    private final class Window {
        private boolean pending;
        private long generation;

        synchronized void sent(boolean async) {
            if (!pending) {
                rounds.incrementAndGet();
                generation++;
            }
            pending = async;
        }

        synchronized long generation() {
            return generation;
        }

        synchronized void waited(long observed) {
            if (generation == observed) {
                pending = false;
            }
        }
    }

    public long count() {
        return rounds.get();
    }

    @Override
    public void commandStarted(CommandStartedEvent event) {
        windows.get().sent(asynchronous.get());
    }

    RedisConnection connection(RedisConnection connection) {
        return (RedisConnection) Proxy.newProxyInstance(
                RedisConnection.class.getClassLoader(),
                new Class<?>[] {RedisConnection.class},
                (proxy, method, args) -> {
                    var result = invoke(connection, method, args);
                    return method.getName().equals("getNativeConnection") ? commands(result) : result;
                });
    }

    Object commands(Object commands) {
        return Proxy.newProxyInstance(
                RedisClusterAsyncCommands.class.getClassLoader(),
                new Class<?>[] {RedisClusterAsyncCommands.class},
                (proxy, method, args) -> {
                    boolean previous = asynchronous.get();
                    asynchronous.set(true);
                    try {
                        var result = invoke(commands, method, args);
                        if (result instanceof RedisFuture<?> future) {
                            var window = windows.get();
                            long generation = window.generation();
                            return future(future, () -> window.waited(generation));
                        }
                        return result;
                    } finally {
                        asynchronous.set(previous);
                    }
                });
    }

    private static RedisFuture<?> future(RedisFuture<?> future, Runnable waited) {
        var observed = new ObservedFuture(future, waited);
        return (RedisFuture<?>) Proxy.newProxyInstance(
                RedisFuture.class.getClassLoader(), new Class<?>[] {RedisFuture.class}, (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("toCompletableFuture")) {
                        return observed;
                    }
                    if (name.equals("get") || name.equals("await")) {
                        waited.run();
                    }
                    var result = invoke(future, method, args);
                    if (name.equals("isDone") && Boolean.TRUE.equals(result)) {
                        waited.run();
                    }
                    return result;
                });
    }

    private static final class ObservedFuture extends CompletableFuture<Object> {
        private final Runnable waited;

        ObservedFuture(RedisFuture<?> future, Runnable waited) {
            this.waited = waited;
            future.whenComplete((value, failure) -> {
                if (failure == null) {
                    complete(value);
                } else {
                    completeExceptionally(failure);
                }
            });
        }

        @Override
        public Object join() {
            waited.run();
            return super.join();
        }

        @Override
        public Object get() throws InterruptedException, ExecutionException {
            waited.run();
            return super.get();
        }

        @Override
        public Object get(long timeout, TimeUnit unit)
                throws InterruptedException, ExecutionException, TimeoutException {
            waited.run();
            return super.get(timeout, unit);
        }
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            // Reflection must preserve the driver's exception, including an interrupted wait.
            throw failure.getCause();
        }
    }
}
