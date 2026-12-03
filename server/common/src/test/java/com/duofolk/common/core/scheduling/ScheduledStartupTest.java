package com.duofolk.common.core.scheduling;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScheduledStartupTest {
    private AnnotationConfigApplicationContext context() {
        var context = new AnnotationConfigApplicationContext();
        context.registerBean(ScheduledTaskValidator.class);
        return context;
    }

    @Test
    void missingBindingFailsDuringActualContextStartup() {
        try (var context = context()) {
            context.registerBean("cleanup", Missing.class);
            var error = assertThrows(IllegalStateException.class, context::refresh);
            assertTrue(error.getMessage().contains("cleanup"));
            assertTrue(error.getMessage().contains("run"));
        }
    }

    @Test
    void reuseAcrossSeparateBeansFailsDuringStartup() {
        try (var context = context()) {
            context.registerBean("first", Assigned.class);
            context.registerBean("second", Assigned.class);
            var error = assertThrows(IllegalStateException.class, context::refresh);
            assertTrue(error.getMessage().contains("first"));
            assertTrue(error.getMessage().contains("second"));
        }
    }

    @Test
    void nonexistentSchedulerFailsDuringStartup() {
        try (var context = context()) {
            context.registerBean("cleanup", Assigned.class);
            assertThrows(IllegalStateException.class, context::refresh);
        }
    }

    @Test
    void validSchedulerStarts() {
        try (var context = context()) {
            context.registerBean("cleanup", Assigned.class);
            context.registerBean(
                    "cleanupScheduler",
                    ScheduledExecutorService.class,
                    () -> Executors.newSingleThreadScheduledExecutor(),
                    definition -> definition.setDestroyMethodName("shutdownNow"));
            assertDoesNotThrow(context::refresh);
        }
    }

    static class Missing {
        @Scheduled(fixedDelay = 1000)
        void run() {}
    }

    static class Assigned {
        @Scheduled(scheduler = "cleanupScheduler", fixedDelay = 1000)
        void run() {}
    }
}
