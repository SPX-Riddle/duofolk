package com.duofolk.common.data;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/** Owns the safety rule that a generator must stop before its lease becomes uncertain. */
public class WorkerLeaseManager {
    private static final Logger LOG = LoggerFactory.getLogger(WorkerLeaseManager.class);
    public static final Duration LEASE_DURATION = Duration.ofSeconds(60);
    public static final Duration RENEW_INTERVAL = Duration.ofSeconds(10);
    private final WorkerLeaseStore store;
    private final WorkerSegment segment;
    private final String ownerId;
    private WorkerLease lease;
    private boolean healthy;
    private Instant lastRenewedAt;

    public WorkerLeaseManager(WorkerLeaseStore store, WorkerSegment segment, String ownerId) {
        this.store = Objects.requireNonNull(store);
        this.segment = Objects.requireNonNull(segment);
        this.ownerId = Objects.requireNonNull(ownerId);
    }

    public synchronized WorkerLease acquire(Instant now) {
        healthy = false;
        lease = store.acquire(segment, ownerId, now, now.plus(LEASE_DURATION))
                .orElseThrow(() -> new IllegalStateException("no worker lease available for " + segment));
        lastRenewedAt = now;
        healthy = true;
        return lease;
    }

    public synchronized boolean renewIfDue(Instant now) {
        if (lease == null || !lease.ownedBy(ownerId) || !lease.validAt(now)) {
            healthy = false;
            return false;
        }
        if (healthy && lastRenewedAt.plus(RENEW_INTERVAL).isAfter(now)) {
            return true;
        }
        try {
            var renewed = store.renew(lease.workerId(), ownerId, now, now.plus(LEASE_DURATION));
            if (renewed.isEmpty()) {
                healthy = false;
                return false;
            }
            lease = renewed.get();
            lastRenewedAt = now;
            healthy = lease.validAt(now) && lease.renewalWindowAt(now);
            return healthy;
        } catch (RuntimeException unavailable) {
            // Not renewed: the lease expires and ID issuing stops until the database is back.
            LOG.warn("Worker lease {} could not be renewed", lease.workerId(), unavailable);
            healthy = false;
            return false;
        }
    }

    public synchronized boolean canIssue(Instant now) {
        return healthy && lease != null && lease.ownedBy(ownerId) && lease.validAt(now) && lease.renewalWindowAt(now);
    }

    public synchronized int workerId() {
        if (lease == null) {
            throw new IllegalStateException("worker lease not acquired");
        }
        return lease.workerId();
    }
}
