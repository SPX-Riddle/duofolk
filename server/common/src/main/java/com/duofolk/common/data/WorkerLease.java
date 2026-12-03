package com.duofolk.common.data;

import java.time.Instant;

public record WorkerLease(int workerId, String ownerId, Instant leaseUntil) {
    public boolean ownedBy(String owner) {
        return ownerId.equals(owner);
    }

    public boolean validAt(Instant now) {
        return leaseUntil.isAfter(now);
    }

    public boolean renewalWindowAt(Instant now) {
        return leaseUntil.minusSeconds(10).isAfter(now);
    }
}
