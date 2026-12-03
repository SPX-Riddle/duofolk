package com.duofolk.common.data;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnowflakeIdGeneratorTest {
    @Test
    void generatesUniqueIdsAndEncodesWorker() {
        AtomicLong clock = new AtomicLong(SnowflakeIdGenerator.EPOCH.toEpochMilli());
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(513, clock::get);
        long first = generator.nextId();
        long second = generator.nextId();
        assertNotEquals(first, second);
        assertEquals(513, SnowflakeIdGenerator.workerFrom(first));
    }

    @Test
    void rejectsLargeClockRollback() {
        AtomicLong clock = new AtomicLong(SnowflakeIdGenerator.EPOCH.toEpochMilli() + 10);
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(1, clock::get);
        generator.nextId();
        clock.set(clock.get() - 6);
        assertThrows(IllegalStateException.class, generator::nextId);
    }

    @Test
    void rejectsWorkerOutsideTenBits() {
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(1024));
    }

    @Test
    void failedOverflowWaitNeverReusesAnAlreadyIssuedSequence() {
        var clock = new AtomicLong(SnowflakeIdGenerator.EPOCH.toEpochMilli() + 100);
        var generator = new SnowflakeIdGenerator(1, clock::get);
        var ids = new HashSet<Long>();
        for (int i = 0; i < 4096; i++) {
            assertTrue(ids.add(generator.nextId()));
        }
        assertThrows(IllegalStateException.class, generator::nextId);
        assertThrows(IllegalStateException.class, generator::nextId);
        clock.incrementAndGet();
        assertTrue(ids.add(generator.nextId()));
    }

    @Test
    void waitsForSmallRollbackAndSequenceOverflowWithoutRepeatingIds() {
        long start = SnowflakeIdGenerator.EPOCH.toEpochMilli() + 100;
        var readings = new AtomicInteger();
        var rollback = new SnowflakeIdGenerator(1, () -> switch (readings.getAndIncrement()) {
            case 0 -> start;
            case 1 -> start - 5;
            default -> start;
        });
        assertNotEquals(rollback.nextId(), rollback.nextId());
        var calls = new AtomicInteger();
        var overflow = new SnowflakeIdGenerator(1, () -> calls.getAndIncrement() <= 4096 ? start : start + 1);
        var ids = new HashSet<Long>();
        for (int i = 0; i < 4097; i++) {
            assertTrue(ids.add(overflow.nextId()));
        }
        assertTrue(ids.stream().anyMatch(id -> SnowflakeIdGenerator.timestampMillisFrom(id) == start + 1));
    }
}
