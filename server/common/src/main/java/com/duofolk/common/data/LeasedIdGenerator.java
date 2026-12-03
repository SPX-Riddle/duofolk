package com.duofolk.common.data;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;

import java.time.Clock;
import java.time.Instant;

/** All application ID allocation passes through the lease safety check. */
public class LeasedIdGenerator implements IdGenerator {
    private final WorkerLeaseManager leases;
    private final Clock clock;
    private SnowflakeIdGenerator generator;

    public LeasedIdGenerator(WorkerLeaseManager leases, Clock clock) {
        this.leases = leases;
        this.clock = clock;
    }

    @Override
    public synchronized long nextId() {
        if (!leases.canIssue(Instant.now(clock))) {
            throw new ApiException(ErrorCode.UNAVAILABLE, "Worker lease is unavailable");
        }
        if (generator == null || generator.workerId() != leases.workerId()) {
            generator = new SnowflakeIdGenerator(leases.workerId(), clock::millis);
        }
        try {
            long id = generator.nextId();
            if (!leases.canIssue(Instant.now(clock))) {
                throw new IllegalStateException("lease expired while generating ID");
            }
            return id;
        } catch (IllegalStateException unavailable) {
            throw new ApiException(ErrorCode.UNAVAILABLE, unavailable.getMessage());
        }
    }
}
