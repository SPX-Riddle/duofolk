package com.duofolk.common.data;

import java.time.Instant;
import java.util.Optional;

public interface WorkerLeaseStore {
    Optional<WorkerLease> acquire(WorkerSegment segment, String ownerId, Instant now, Instant leaseUntil);

    Optional<WorkerLease> renew(int workerId, String ownerId, Instant now, Instant leaseUntil);
}
