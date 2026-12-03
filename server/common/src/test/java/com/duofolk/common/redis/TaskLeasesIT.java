package com.duofolk.common.redis;

import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import com.duofolk.common.test.TestRedis;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskLeasesIT {
    @Test
    void oneReplicaRunsATaskAndAnotherTakesOverWhenItStops() throws Exception {
        DockerRequirement.check();
        try (var valkey = IntegrationContainers.valkey()) {
            valkey.start();
            try (var redis = TestRedis.connect("redis://" + valkey.getHost() + ":" + valkey.getMappedPort(6379))) {
                var a = new TaskLeases(redis.template(), Duration.ofMillis(500));
                var b = new TaskLeases(redis.template(), Duration.ofMillis(500));
                var runs = new AtomicInteger();
                for (int i = 0; i < 5; i++) {
                    assertTrue(a.run("lease:task", runs::incrementAndGet));
                    assertFalse(b.run("lease:task", runs::incrementAndGet));
                    Thread.sleep(200);
                }
                assertEquals(5, runs.get(), "the holder renews its lease on every run");
                assertTrue(b.run("lease:other", () -> {}), "each task has its own lease");

                // A replica that stops cleanly hands its tasks over at once.
                a.close();
                assertTrue(b.run("lease:task", runs::incrementAndGet));
                assertFalse(a.run("lease:task", runs::incrementAndGet));

                // One that stops without closing hands them over when its lease lapses.
                Thread.sleep(700);
                assertTrue(a.run("lease:task", runs::incrementAndGet));
                assertFalse(b.run("lease:task", runs::incrementAndGet));
                assertEquals(7, runs.get());

                // Without Valkey every replica runs, as before leases.
                var docker = DockerClientFactory.instance().client();
                docker.pauseContainerCmd(valkey.getContainerId()).exec();
                try {
                    assertTrue(a.run("lease:task", runs::incrementAndGet));
                    assertTrue(b.run("lease:task", runs::incrementAndGet));
                } finally {
                    docker.unpauseContainerCmd(valkey.getContainerId()).exec();
                }
                assertEquals(9, runs.get());
            }
        }
    }
}
