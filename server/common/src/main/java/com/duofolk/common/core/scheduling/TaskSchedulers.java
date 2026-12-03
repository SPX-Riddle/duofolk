package com.duofolk.common.core.scheduling;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class TaskSchedulers {
    private TaskSchedulers() {}

    public static ThreadPoolTaskScheduler monitored(String taskName, Duration maximum, MeterRegistry metrics) {
        if (maximum.isNegative() || maximum.isZero()) {
            throw new IllegalArgumentException("Task duration must be positive");
        }
        var watchdog = new ScheduledThreadPoolExecutor(1, runnable -> {
            var thread = new Thread(runnable, "watch-" + taskName);
            thread.setDaemon(true);
            return thread;
        });
        watchdog.setRemoveOnCancelPolicy(true);
        var scheduler = new ThreadPoolTaskScheduler() {
            @Override
            public void destroy() {
                super.destroy();
                watchdog.shutdownNow();
            }
        };
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("sched-" + taskName + "-");
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setTaskDecorator(task -> () -> {
            long started = System.nanoTime();
            var alarm = watchdog.schedule(
                    () -> {
                        LoggerFactory.getLogger(TaskSchedulers.class)
                                .warn("Scheduled task exceeded duration: {}", taskName);
                        metrics.counter("scheduled.task.timeouts", "task", taskName)
                                .increment();
                    },
                    maximum.toNanos(),
                    TimeUnit.NANOSECONDS);
            try {
                task.run();
            } finally {
                alarm.cancel(false);
                metrics.timer("scheduled.task.duration", "task", taskName)
                        .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
            }
        });
        return scheduler;
    }
}
