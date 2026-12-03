package com.duofolk.chat;

import com.duofolk.common.core.scheduling.TaskSchedulers;
import com.duofolk.common.redis.TaskLeases;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;

/**
 * Every scheduled task of the chat service: its interval, and the longest run before the watchdog warns.
 * Each task has its own single-thread scheduler so a slow task cannot delay the others.
 */
@Configuration(proxyBeanMethods = false)
public class ChatSchedules {
    /** Database scans that pick up committed work; MQ signals only shorten their delay. */
    public static final long SCAN_DELAY_MS = 1_000;

    /** Repeats deliveries a crash or an outage interrupted; a delivery normally finishes right after its commit. */
    public static final long FANOUT_SCAN_DELAY_MS = 5_000;

    public static final long SEARCH_INITIAL_DELAY_MS = 5_000;
    public static final long DELIVERY_DELAY_MS = 2_000;
    public static final long CLEANUP_DELAY_MS = 60_000;
    /** The cleanup lock outlives the slowest expected run, so two replicas never clean at once. */
    public static final Duration CLEANUP_LOCK = Duration.ofMinutes(5);

    /**
     * The scans that one replica runs at a time (09 section 5.7) keep their lease by running every few seconds;
     * when the holder stops, another replica takes them over within this long.
     */
    public static final Duration TASK_LEASE = Duration.ofSeconds(15);

    public static final String FANOUT_LEASE = "chat:lease:fanout";
    public static final String SEARCH_LEASE = "chat:lease:search";
    public static final String DELIVERY_LEASE = "chat:lease:delivery";

    @Bean(destroyMethod = "close")
    TaskLeases chatTaskLeases(StringRedisTemplate redis) {
        return new TaskLeases(redis, TASK_LEASE);
    }

    @Bean
    ThreadPoolTaskScheduler chatFanoutScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("chat-fanout", Duration.ofMinutes(1), metrics);
    }

    @Bean
    ThreadPoolTaskScheduler chatSearchScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("chat-search", Duration.ofMinutes(2), metrics);
    }

    @Bean
    ThreadPoolTaskScheduler chatCleanupScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("chat-cleanup", CLEANUP_LOCK, metrics);
    }

    @Bean
    ThreadPoolTaskScheduler chatLifecycleScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("chat-lifecycle", Duration.ofMinutes(2), metrics);
    }

    @Bean
    ThreadPoolTaskScheduler chatDeliveryScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("chat-delivery", Duration.ofMinutes(1), metrics);
    }
}
