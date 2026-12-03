package com.duofolk.common.core.scheduling;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NamedSchedulerRegistryTest {
    @Test
    void createsIndependentNamedSchedulers() throws Exception {
        try (var registry = new NamedSchedulerRegistry()) {
            var blocked = new CountDownLatch(1);
            var other = new CountDownLatch(1);
            registry.create("blocked").submit(() -> {
                try {
                    blocked.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            registry.create("other").submit(other::countDown);
            assertTrue(other.await(1, TimeUnit.SECONDS));
            blocked.countDown();
        }
    }

    @Test
    void rejectsMissingAndSharedBindings() {
        assertThrows(IllegalStateException.class, () -> NamedSchedulerRegistry.validateBindings(Map.of("a", "")));
        assertThrows(
                IllegalStateException.class, () -> NamedSchedulerRegistry.validateBindings(Map.of("a", "x", "b", "x")));
    }

    @Test
    void validatesSpringScheduledMethods() {
        assertThrows(IllegalStateException.class, () -> ScheduledTaskValidator.validate(MissingScheduler.class));
        assertDoesNotThrow(() -> ScheduledTaskValidator.validate(AssignedScheduler.class));
    }

    static final class MissingScheduler {
        @Scheduled(fixedDelay = 1000)
        void run() {}
    }

    static final class AssignedScheduler {
        @Scheduled(fixedDelay = 1000, scheduler = "cleanup")
        void run() {}
    }
}
