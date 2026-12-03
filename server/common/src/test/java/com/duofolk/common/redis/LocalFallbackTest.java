package com.duofolk.common.redis;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class LocalFallbackTest {
    @Test
    void expiredUsersDoNotAccumulateDuringAnOutage() {
        var local = new InMemoryRateLimitStore();
        for (int i = 0; i < 1000; i++) {
            local.increment("user:" + i, Instant.ofEpochSecond(1), 60);
        }
        assertEquals(1000, local.retainedWindows());
        assertEquals(1, local.increment("new-user", Instant.ofEpochSecond(61), 60));
        assertEquals(1, local.retainedWindows());
    }

    @Test
    void lockedTasksSkipContendersAndReleaseAfterFailure() {
        var task = new LockedTask(new DistributedLock(new InMemoryLockStore()));
        assertThrows(
                IllegalStateException.class,
                () -> task.run("cleanup", Duration.ofSeconds(30), () -> {
                    assertFalse(task.run("cleanup", Duration.ofSeconds(30), () -> fail("lock is owned")));
                    throw new IllegalStateException("task failed");
                }));
        assertTrue(task.run("cleanup", Duration.ofSeconds(30), () -> {}));
    }
}
