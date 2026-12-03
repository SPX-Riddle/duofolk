package com.duofolk.common.data;

import com.duofolk.common.core.ApiException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerLeaseManagerTest {
    @Test
    void renewsEveryTenSecondsAndFailsClosedOnStoreExceptions() {
        FakeStore store = new FakeStore();
        WorkerLeaseManager manager = new WorkerLeaseManager(store, WorkerSegment.USER, "a");
        Instant t = Instant.parse("2026-10-30T08:00:00Z");
        manager.acquire(t);
        assertTrue(manager.renewIfDue(t.plusSeconds(9)));
        assertEquals(0, store.renewals);
        assertTrue(manager.renewIfDue(t.plusSeconds(10)));
        assertEquals(1, store.renewals);
        store.throwOnRenew = true;
        assertFalse(manager.renewIfDue(t.plusSeconds(20)));
        var ids = new LeasedIdGenerator(manager, Clock.fixed(t.plusSeconds(21), ZoneOffset.UTC));
        assertThrows(ApiException.class, ids::nextId);
        store.throwOnRenew = false;
        assertTrue(manager.renewIfDue(t.plusSeconds(22)));
        assertDoesNotThrow(ids::nextId);
    }

    @Test
    void acquiresAndRenewsBeforeSafetyWindow() {
        FakeStore store = new FakeStore();
        WorkerLeaseManager manager = new WorkerLeaseManager(store, WorkerSegment.CHAT, "a");
        Instant t = Instant.parse("2026-10-30T08:00:00Z");
        manager.acquire(t);
        assertTrue(manager.canIssue(t.plusSeconds(49)));
        assertTrue(manager.renewIfDue(t.plusSeconds(50)));
        assertEquals(513, manager.workerId());
    }

    @Test
    void stopsIssuingWhenRenewalFails() {
        FakeStore store = new FakeStore();
        WorkerLeaseManager manager = new WorkerLeaseManager(store, WorkerSegment.USER, "a");
        Instant t = Instant.parse("2026-10-30T08:00:00Z");
        manager.acquire(t);
        store.failRenew = true;
        assertFalse(manager.renewIfDue(t.plusSeconds(51)));
        assertFalse(manager.canIssue(t.plusSeconds(51)));
    }

    private static final class FakeStore implements WorkerLeaseStore {
        int renewals;
        boolean throwOnRenew;
        boolean failRenew;
        WorkerLease lease = new WorkerLease(513, "a", Instant.parse("2026-10-30T08:01:00Z"));

        public Optional<WorkerLease> acquire(WorkerSegment s, String owner, Instant now, Instant until) {
            return Optional.of(new WorkerLease(s == WorkerSegment.USER ? 1 : 513, owner, until));
        }

        public Optional<WorkerLease> renew(int id, String owner, Instant now, Instant until) {
            renewals++;
            if (throwOnRenew) {
                throw new IllegalStateException("database unavailable");
            }
            return failRenew ? Optional.empty() : Optional.of(new WorkerLease(id, owner, until));
        }
    }
}
