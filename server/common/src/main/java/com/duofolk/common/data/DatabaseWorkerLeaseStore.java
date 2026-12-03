package com.duofolk.common.data;

import com.duofolk.common.data.mapper.WorkerLeaseMapper;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Optional;

/**
 * MySQL-backed worker allocation. Allocation and renewal are serialized by the row lock. Leases are acquired
 * while the application context starts, before transactional proxies exist, so the transactions are explicit.
 */
public final class DatabaseWorkerLeaseStore implements WorkerLeaseStore {
    private final WorkerLeaseMapper leases;
    private final TransactionTemplate transaction;

    public DatabaseWorkerLeaseStore(WorkerLeaseMapper leases, TransactionTemplate transaction) {
        this.leases = leases;
        this.transaction = transaction;
    }

    @Override
    public Optional<WorkerLease> acquire(WorkerSegment segment, String ownerId, Instant now, Instant leaseUntil) {
        return transaction.execute(status -> {
            for (int workerId = segment.min(); workerId <= segment.max(); workerId++) {
                leases.ensure(workerId, now.minusSeconds(60), now);
                var row = leases.lock(workerId);
                var existing = new WorkerLease(workerId, row.getOwnerId(), row.getLeaseUntil());
                if (existing.ownedBy(ownerId) || !existing.validAt(now)) {
                    leases.assign(workerId, ownerId, leaseUntil, now);
                    return Optional.of(new WorkerLease(workerId, ownerId, leaseUntil));
                }
            }
            return Optional.empty();
        });
    }

    @Override
    public Optional<WorkerLease> renew(int workerId, String ownerId, Instant now, Instant leaseUntil) {
        return transaction.execute(status -> leases.renew(workerId, ownerId, leaseUntil, now) == 1
                ? Optional.of(new WorkerLease(workerId, ownerId, leaseUntil))
                : Optional.empty());
    }
}
