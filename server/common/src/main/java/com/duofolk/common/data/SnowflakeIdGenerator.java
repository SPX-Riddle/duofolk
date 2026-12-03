package com.duofolk.common.data;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongSupplier;

/** 1 sign + 41 timestamp + 10 worker + 12 sequence bits. */
public final class SnowflakeIdGenerator implements IdGenerator {
    public static final Instant EPOCH = Instant.parse("2026-01-01T00:00:00Z");
    private static final long WORKER_BITS = 10;
    private static final long SEQUENCE_BITS = 12;
    private static final long MAX_WORKER = (1L << WORKER_BITS) - 1;
    private static final long MAX_SEQUENCE = (1L << SEQUENCE_BITS) - 1;
    private static final long WORKER_SHIFT = SEQUENCE_BITS;
    private static final long TIMESTAMP_SHIFT = WORKER_BITS + SEQUENCE_BITS;
    private static final long MAX_ROLLBACK_MILLIS = 5;

    private final int workerId;
    private final LongSupplier nowMillis;
    private long lastMillis = -1;
    private long sequence;

    public SnowflakeIdGenerator(int workerId) {
        this(workerId, () -> System.currentTimeMillis());
    }

    public SnowflakeIdGenerator(int workerId, LongSupplier nowMillis) {
        if (workerId < 0 || workerId > MAX_WORKER) {
            throw new IllegalArgumentException("workerId must be 0..1023");
        }
        this.workerId = workerId;
        this.nowMillis = Objects.requireNonNull(nowMillis);
    }

    public synchronized long nextId() {
        long current = nowMillis.getAsLong();
        if (current < lastMillis) {
            long rollback = lastMillis - current;
            if (rollback > MAX_ROLLBACK_MILLIS) {
                throw new IllegalStateException("clock moved backwards by " + rollback + "ms");
            }
            current = waitUntil(lastMillis);
        }
        long nextSequence = 0;
        if (current == lastMillis) {
            nextSequence = (sequence + 1) & MAX_SEQUENCE;
            if (nextSequence == 0) {
                current = waitUntil(lastMillis + 1);
            }
        }
        long timestamp = current - EPOCH.toEpochMilli();
        if (timestamp < 0 || timestamp >= (1L << 41)) {
            throw new IllegalStateException("timestamp outside Snowflake range");
        }
        // A failed wait must leave the exhausted sequence intact for the next caller.
        lastMillis = current;
        sequence = nextSequence;
        return (timestamp << TIMESTAMP_SHIFT) | ((long) workerId << WORKER_SHIFT) | sequence;
    }

    private long waitUntil(long target) {
        long current = nowMillis.getAsLong();
        long deadline = System.nanoTime() + Duration.ofMillis(10).toNanos();
        while (current < target) {
            if (Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline) {
                throw new IllegalStateException("clock did not advance within the safety bound");
            }
            LockSupport.parkNanos(50_000);
            current = nowMillis.getAsLong();
        }
        return current;
    }

    public static int workerFrom(long id) {
        return (int) ((id >>> WORKER_SHIFT) & MAX_WORKER);
    }

    /** The smallest ID generated at or after this time, for ID ranges by age. */
    public static long lowestIdAt(long millis) {
        return (millis - EPOCH.toEpochMilli()) << TIMESTAMP_SHIFT;
    }

    public static long timestampMillisFrom(long id) {
        return (id >>> TIMESTAMP_SHIFT) + EPOCH.toEpochMilli();
    }

    public int workerId() {
        return workerId;
    }
}
