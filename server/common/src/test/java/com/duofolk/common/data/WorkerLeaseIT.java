package com.duofolk.common.data;

import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestMybatis;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerLeaseIT {
    @Test
    void simultaneousInstancesNeverAcquireTheSameWorkerAndExpiredLeasesCanBeReused() throws Exception {
        DockerRequirement.check();
        try (var mysql = IntegrationContainers.mysql()) {
            mysql.start();
            var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            var jdbc = new JdbcTemplate(source);
            jdbc.execute("""
                CREATE TABLE worker_lease (
                    worker_id SMALLINT PRIMARY KEY,
                    owner_id VARCHAR(128) NOT NULL,
                    lease_until TIMESTAMP(3) NOT NULL,
                    updated_at TIMESTAMP(3) NOT NULL
                )
                """);
            var store = new DatabaseWorkerLeaseStore(
                    TestMybatis.workerLeases(source),
                    new TransactionTemplate(new DataSourceTransactionManager(source)));
            var start = new CountDownLatch(1);
            Instant now = Instant.now();
            try (var threads = Executors.newFixedThreadPool(2)) {
                var first = threads.submit(() -> {
                    start.await();
                    return store.acquire(WorkerSegment.USER, "a", now, now.plusSeconds(60))
                            .orElseThrow();
                });
                var second = threads.submit(() -> {
                    start.await();
                    return store.acquire(WorkerSegment.USER, "b", now, now.plusSeconds(60))
                            .orElseThrow();
                });
                start.countDown();
                WorkerLease a = first.get(20, TimeUnit.SECONDS);
                WorkerLease b = second.get(20, TimeUnit.SECONDS);
                assertNotEquals(a.workerId(), b.workerId());
                assertTrue(
                        store.renew(a.workerId(), "b", now, now.plusSeconds(60)).isEmpty());
                assertTrue(store.renew(a.workerId(), "a", now.plusSeconds(61), now.plusSeconds(121))
                        .isEmpty());
                var replacement = store.acquire(WorkerSegment.USER, "c", now.plusSeconds(61), now.plusSeconds(121))
                        .orElseThrow();
                assertEquals(0, replacement.workerId());
            }
        }
    }
}
