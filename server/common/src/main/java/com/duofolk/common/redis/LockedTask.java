package com.duofolk.common.redis;

import java.time.Duration;
import java.util.UUID;

/** Tasks must be idempotent: a process pause may outlive the lock lease. */
public class LockedTask {
    private final DistributedLock lock;

    public LockedTask(DistributedLock lock) {
        this.lock = lock;
    }

    public boolean run(String key, Duration lease, Runnable task) {
        String token = UUID.randomUUID().toString();
        if (lock.tryAcquire(key, token, lease).isEmpty()) {
            return false;
        }
        try {
            task.run();
            return true;
        } finally {
            lock.release(key, token);
        }
    }
}
