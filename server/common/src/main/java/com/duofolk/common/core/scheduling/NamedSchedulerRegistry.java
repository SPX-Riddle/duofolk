package com.duofolk.common.core.scheduling;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;

public final class NamedSchedulerRegistry implements AutoCloseable {
    private final Map<String, ScheduledExecutorService> schedulers = new LinkedHashMap<>();

    public synchronized ScheduledExecutorService create(String taskName) {
        return create(taskName, 1);
    }

    public synchronized ScheduledExecutorService create(String taskName, int threads) {
        Objects.requireNonNull(taskName);
        if (taskName.isBlank() || threads < 1) {
            throw new IllegalArgumentException("invalid scheduler configuration");
        }
        if (schedulers.containsKey(taskName)) {
            throw new IllegalStateException("duplicate scheduler: " + taskName);
        }
        var executor = new ScheduledThreadPoolExecutor(threads, namedFactory(taskName));
        executor.setRemoveOnCancelPolicy(true);
        schedulers.put(taskName, executor);
        return executor;
    }

    public static void validateBindings(Map<String, String> methodToScheduler) {
        var owners = new LinkedHashMap<String, String>();
        for (var entry : methodToScheduler.entrySet()) {
            if (entry.getValue() == null || entry.getValue().isBlank()) {
                throw new IllegalStateException("scheduled method has no scheduler: " + entry.getKey());
            }
            var previous = owners.putIfAbsent(entry.getValue(), entry.getKey());
            if (previous != null) {
                throw new IllegalStateException("scheduler reused by " + previous + " and " + entry.getKey());
            }
        }
    }

    private static ThreadFactory namedFactory(String taskName) {
        return runnable -> {
            Thread t = new Thread(runnable, "sched-" + taskName);
            t.setDaemon(true);
            return t;
        };
    }

    @Override
    public synchronized void close() {
        schedulers.values().forEach(ScheduledExecutorService::shutdownNow);
        schedulers.clear();
    }
}
