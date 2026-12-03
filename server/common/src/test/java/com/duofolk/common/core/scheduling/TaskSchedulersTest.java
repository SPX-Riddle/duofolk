package com.duofolk.common.core.scheduling;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskSchedulersTest {
    @Test
    void aStuckTaskReportsTimeoutWithoutDelayingAnotherTask() throws Exception {
        var metrics = new SimpleMeterRegistry();
        var blocked = TaskSchedulers.monitored("blocked", Duration.ofMillis(20), metrics);
        var other = TaskSchedulers.monitored("other", Duration.ofSeconds(10), metrics);
        blocked.initialize();
        other.initialize();
        var release = new CountDownLatch(1);
        var executed = new CountDownLatch(1);
        try {
            blocked.schedule(
                    () -> {
                        try {
                            release.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    },
                    Instant.now());
            other.schedule(executed::countDown, Instant.now());
            assertTrue(executed.await(2, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (metrics.find("scheduled.task.timeouts").counter() == null && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(
                    1,
                    metrics.get("scheduled.task.timeouts")
                            .tag("task", "blocked")
                            .counter()
                            .count());
        } finally {
            release.countDown();
            blocked.destroy();
            other.destroy();
            metrics.close();
        }
    }
}
