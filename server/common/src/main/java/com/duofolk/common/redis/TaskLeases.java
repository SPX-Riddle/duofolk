package com.duofolk.common.redis;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One replica at a time runs a background task: the replica holding the task's lease in Valkey. Each run renews the
 * lease with one script, so a task that runs more often than its lease lasts stays on one replica; another replica
 * takes over once the lease lapses, or at once when the holder closes. Tasks must still be idempotent: a pause
 * longer than the lease lets a second replica start. While Valkey is unreachable every replica runs its tasks, as
 * they did before leases existed.
 */
public final class TaskLeases implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(TaskLeases.class);
    private static final RedisScript<Long> HOLD = RedisScript.of("""
        local held = redis.call('GET', KEYS[1])
        if held == ARGV[1] then
          redis.call('PEXPIRE', KEYS[1], ARGV[2])
          return 1
        end
        if held then return 0 end
        redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2])
        return 1
        """, Long.class);
    private static final RedisScript<Long> RELEASE = RedisScript.of(DistributedLock.RELEASE_LUA, Long.class);

    private final StringRedisTemplate redis;
    private final Duration lease;
    private final String owner = UUID.randomUUID().toString();
    /** The keys this replica took, released when it closes. */
    private final Set<String> taken = ConcurrentHashMap.newKeySet();

    private volatile boolean unreachable;

    public TaskLeases(StringRedisTemplate redis, Duration lease) {
        if (lease.toMillis() <= 0) {
            throw new IllegalArgumentException("A lease must last at least a millisecond");
        }
        this.redis = Objects.requireNonNull(redis);
        this.lease = lease;
    }

    /** Runs the task if this replica holds the lease or takes it now; false when another replica holds it. */
    public boolean run(String key, Runnable task) {
        if (!hold(key)) {
            return false;
        }
        task.run();
        return true;
    }

    /** Renews or takes the lease, in one round trip. */
    public boolean hold(String key) {
        boolean held;
        try {
            held = Long.valueOf(1).equals(redis.execute(HOLD, List.of(key), owner, Long.toString(lease.toMillis())));
        } catch (DataAccessException failure) {
            if (!unreachable) {
                unreachable = true;
                LOG.warn("Valkey is unreachable; background tasks run on every replica until it returns", failure);
            }
            return true;
        }
        if (unreachable) {
            unreachable = false;
            LOG.info("Valkey is reachable again; background tasks run on one replica");
        }
        if (held) {
            taken.add(key);
        } else {
            taken.remove(key);
        }
        return held;
    }

    /** Gives up every lease this replica holds, so another replica takes the tasks over on its next run. */
    @Override
    public void close() {
        for (String key : taken) {
            try {
                redis.execute(RELEASE, List.of(key), owner);
            } catch (DataAccessException failure) {
                // The lease lapses on its own.
                LOG.debug("Task lease {} not released", key, failure);
            }
        }
        taken.clear();
    }
}
