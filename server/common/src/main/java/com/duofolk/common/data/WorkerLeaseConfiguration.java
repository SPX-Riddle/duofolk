package com.duofolk.common.data;

import com.duofolk.common.core.scheduling.TaskSchedulers;
import com.duofolk.common.data.mapper.WorkerLeaseMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Common mappers are bound through their XML namespace and read from the SqlSessionTemplate. */
@AutoConfiguration(afterName = "com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration")
@ConditionalOnClass(SqlSessionTemplate.class)
@EnableScheduling
@ConditionalOnProperty("duofolk.worker-segment")
public class WorkerLeaseConfiguration {
    @Bean
    @DependsOnDatabaseInitialization
    WorkerLeaseManager workerLeaseManager(
            SqlSessionTemplate sessions, PlatformTransactionManager transactions, Environment environment) {
        var segment = WorkerSegment.valueOf(environment.getRequiredProperty("duofolk.worker-segment"));
        var manager = new WorkerLeaseManager(
                new DatabaseWorkerLeaseStore(
                        sessions.getMapper(WorkerLeaseMapper.class), new TransactionTemplate(transactions)),
                segment,
                UUID.randomUUID().toString());
        manager.acquire(Instant.now());
        return manager;
    }

    @Bean
    IdGenerator idGenerator(WorkerLeaseManager leases) {
        return new LeasedIdGenerator(leases, Clock.systemUTC());
    }

    @Bean
    ThreadPoolTaskScheduler workerLeaseScheduler(MeterRegistry metrics) {
        return TaskSchedulers.monitored("worker-lease", Duration.ofSeconds(5), metrics);
    }

    @Bean
    LeaseMaintenance leaseMaintenance(WorkerLeaseManager leases) {
        return new LeaseMaintenance(leases);
    }

    @Bean
    HealthIndicator workerLeaseHealthIndicator(WorkerLeaseManager leases) {
        return () -> leases.canIssue(Instant.now())
                ? Health.up().build()
                : Health.down().build();
    }

    public static final class LeaseMaintenance {
        private final WorkerLeaseManager leases;

        LeaseMaintenance(WorkerLeaseManager leases) {
            this.leases = leases;
        }

        @Scheduled(fixedDelay = 10_000, scheduler = "workerLeaseScheduler")
        public void renew() {
            Instant now = Instant.now();
            if (!leases.renewIfDue(now)) {
                // Reacquisition must succeed before readiness or ID allocation can recover.
                leases.acquire(now);
            }
        }
    }
}
