package com.duofolk.admin;

import com.duofolk.common.redis.TaskLeases;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Recovers interrupted administrator and management operations and prunes old operation records. Each task runs on
 * the replica holding its lease.
 */
@Component
public class AdminMaintenance {
    private final AdminAccounts accounts;
    private final ManagementOperations operations;
    private final int retentionDays;
    private final TaskLeases leases;

    public AdminMaintenance(
            AdminAccounts accounts,
            ManagementOperations operations,
            @Value("${duofolk.admin.operation-retention-days}") int retentionDays,
            TaskLeases leases) {
        if (retentionDays < 1 || retentionDays > 3650) {
            throw new IllegalArgumentException("Admin operation retention must be 1..3650 days");
        }
        this.accounts = accounts;
        this.operations = operations;
        this.retentionDays = retentionDays;
        this.leases = leases;
    }

    @Scheduled(
            fixedDelay = AdminSchedules.RECOVERY_DELAY_MS,
            initialDelay = AdminSchedules.RECOVERY_DELAY_MS,
            scheduler = "adminRecoveryScheduler")
    public void recoverAccounts() {
        leases.run(AdminSchedules.ACCOUNT_RECOVERY_LEASE, () -> accounts.recover(Instant.now()));
    }

    @Scheduled(
            fixedDelay = AdminSchedules.RECOVERY_DELAY_MS,
            initialDelay = AdminSchedules.RECOVERY_DELAY_MS,
            scheduler = "managementRecoveryScheduler")
    public void recoverManagement() {
        leases.run(AdminSchedules.MANAGEMENT_RECOVERY_LEASE, operations::recover);
    }

    @Scheduled(
            fixedDelay = AdminSchedules.RETENTION_DELAY_MS,
            initialDelay = AdminSchedules.RETENTION_DELAY_MS,
            scheduler = "adminRetentionScheduler")
    public void prune() {
        leases.run(AdminSchedules.RETENTION_LEASE, () -> accounts.prune(Instant.now(), retentionDays));
    }
}
