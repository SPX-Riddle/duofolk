package com.duofolk.common.mq;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** A service schedules this scanner; a task is delivered once the broker accepted its message. */
public final class ReliableTaskDispatcher {
    private static final Logger LOG = LoggerFactory.getLogger(ReliableTaskDispatcher.class);
    private final ReliableTasks tasks;
    private final RocketMqSender sender;
    private final MeterRegistry metrics;
    private final long generation;
    /**
     * Capped at seconds, not minutes: during a broker outage every attempt fails fast, and a longer cap kept
     * committed events back for up to that long after the broker returned.
     */
    private final RetryPolicy retry = new RetryPolicy(Duration.ofSeconds(1), Duration.ofSeconds(10), Integer.MAX_VALUE);

    public ReliableTaskDispatcher(ReliableTasks tasks, RocketMqSender sender, MeterRegistry metrics, long generation) {
        this.tasks = tasks;
        this.sender = sender;
        this.metrics = metrics;
        this.generation = generation;
        metrics.gauge("reliable.tasks.pending", tasks, ReliableTasks::pendingCount);
    }

    /**
     * Returns how many claimed tasks could not be sent; they are retried after their delay. The claimed tasks are
     * sent side by side; each one is then recorded by its own outcome, so a failure delays only that task.
     */
    public int dispatchOnce(int batchSize) {
        var claimed = tasks.claim(batchSize, Duration.ofSeconds(30), generation);
        var sends = claimed.stream().map(this::send).toList();
        int failed = 0;
        for (int i = 0; i < claimed.size(); i++) {
            var task = claimed.get(i);
            try {
                sends.get(i).join();
                tasks.sent(task);
                metrics.counter("reliable.tasks.sent").increment();
            } catch (RuntimeException failure) {
                var cause = failure instanceof CompletionException && failure.getCause() != null
                        ? failure.getCause()
                        : failure;
                LOG.warn("Reliable task {} will be retried", task.taskId(), cause);
                tasks.retry(task, retry.delayFor(task.attempts()));
                metrics.counter("reliable.tasks.retries").increment();
                failed++;
            }
        }
        return failed;
    }

    private CompletableFuture<Void> send(ReliableTasks.Delivery task) {
        var properties = new HashMap<>(Map.of(
                "taskId",
                task.taskId(),
                "purpose",
                task.purpose(),
                "target",
                task.target(),
                "recoveryGeneration",
                Long.toString(generation)));
        if (task.traceparent() != null) {
            properties.put("traceparent", task.traceparent());
        }
        try {
            return sender.sendAsync(
                    task.topic(), task.payload().getBytes(StandardCharsets.UTF_8), null, null, properties);
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }
}
