package com.duofolk.admin;

import com.duofolk.common.core.scheduling.TaskSchedulers;
import com.duofolk.common.redis.TaskLeases;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;

/** Every scheduled task of the admin service: its interval and the longest run before a warning. */
@Configuration(proxyBeanMethods = false)
public class AdminSchedules {
    static final long RECOVERY_DELAY_MS = 5_000;
    static final long RETENTION_DELAY_MS = 3_600_000;
    static final Duration RECOVERY_WATCHDOG = Duration.ofSeconds(10);
    static final Duration RETENTION_WATCHDOG = Duration.ofSeconds(10);

    /** One replica at a time runs each task (09 section 5.7); another takes over within this long. */
    static final Duration TASK_LEASE = Duration.ofSeconds(15);

    static final String ACCOUNT_RECOVERY_LEASE = "admin:lease:account-recovery";
    static final String MANAGEMENT_RECOVERY_LEASE = "admin:lease:management-recovery";
    static final String RETENTION_LEASE = "admin:lease:retention";

    @Bean(destroyMethod = "close")
    TaskLeases adminTaskLeases(StringRedisTemplate redis) {
        return new TaskLeases(redis, TASK_LEASE);
    }

    @Bean
    ThreadPoolTaskScheduler adminRecoveryScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("admin-recovery", RECOVERY_WATCHDOG, metrics);
    }

    @Bean
    ThreadPoolTaskScheduler managementRecoveryScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("management-receipts", RECOVERY_WATCHDOG, metrics);
    }

    @Bean
    ThreadPoolTaskScheduler adminRetentionScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("admin-retention", RETENTION_WATCHDOG, metrics);
    }
}
