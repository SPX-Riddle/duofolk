package com.duofolk.user;

import com.duofolk.common.core.scheduling.TaskSchedulers;
import com.duofolk.common.redis.TaskLeases;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;

/**
 * Every scheduled task of the user service: its interval, and the longest run before the watchdog warns.
 * Each task has its own single-thread scheduler so a slow task cannot delay the others.
 */
@Configuration(proxyBeanMethods = false)
public class UserSchedules {
    public static final long ACCOUNT_EVENTS_DELAY_MS = 1_000;
    public static final long SEARCH_DELAY_MS = 1_000;
    public static final long SEARCH_INITIAL_DELAY_MS = 5_000;
    public static final long FRIEND_MAINTENANCE_DELAY_MS = 60_000;
    public static final long AUTHENTICATION_RECOVERY_DELAY_MS = 5_000;

    /**
     * The tasks that one replica runs at a time (09 section 5.7): a holder that runs more often than this keeps
     * its lease; when it stops, another replica takes the task over within this long. The account event publisher
     * and the search event consumer need none: they claim outbox rows and broker messages one by one.
     */
    public static final Duration TASK_LEASE = Duration.ofSeconds(15);

    public static final String SEARCH_LEASE = "user:lease:search";
    public static final String FRIEND_MAINTENANCE_LEASE = "user:lease:friend-maintenance";
    public static final String AUTHENTICATION_RECOVERY_LEASE = "user:lease:authentication-recovery";

    @Bean(destroyMethod = "close")
    TaskLeases userTaskLeases(StringRedisTemplate redis) {
        return new TaskLeases(redis, TASK_LEASE);
    }

    @Bean
    ThreadPoolTaskScheduler accountEventsScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("account-events", Duration.ofMinutes(1), metrics);
    }

    @Bean
    ThreadPoolTaskScheduler userSearchScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("user-search", Duration.ofMinutes(2), metrics);
    }

    @Bean
    ThreadPoolTaskScheduler userSearchConsumerScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("user-search-consumer", Duration.ofSeconds(30), metrics);
    }

    @Bean
    ThreadPoolTaskScheduler friendMaintenanceScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("friend-maintenance", Duration.ofSeconds(30), metrics);
    }

    @Bean
    ThreadPoolTaskScheduler authenticationRecoveryScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("authentication-recovery", Duration.ofSeconds(10), metrics);
    }
}
