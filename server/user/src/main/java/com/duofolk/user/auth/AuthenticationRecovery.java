package com.duofolk.user.auth;

import com.duofolk.common.redis.TaskLeases;
import com.duofolk.user.UserSchedules;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Finishes or aborts authentication changes that a crash left between their two commits, on the replica holding
 * the task's lease.
 */
@Component
public class AuthenticationRecovery {
    private final AuthenticationMutations mutations;
    private final TaskLeases leases;

    public AuthenticationRecovery(AuthenticationMutations mutations, TaskLeases leases) {
        this.mutations = mutations;
        this.leases = leases;
    }

    @Scheduled(
            fixedDelay = UserSchedules.AUTHENTICATION_RECOVERY_DELAY_MS,
            initialDelay = UserSchedules.AUTHENTICATION_RECOVERY_DELAY_MS,
            scheduler = "authenticationRecoveryScheduler")
    public void recover() {
        leases.run(UserSchedules.AUTHENTICATION_RECOVERY_LEASE, () -> mutations.recover(Instant.now()));
    }
}
