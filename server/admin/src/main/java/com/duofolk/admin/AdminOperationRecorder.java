package com.duofolk.admin;

import com.duofolk.admin.entity.AdminOperationDO;
import com.duofolk.admin.mapper.AdminOperationMapper;
import com.duofolk.common.core.protocol.ProtocolError;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Persists the operation intent and returns the first record for a retried operation id. */
@Service
public class AdminOperationRecorder {
    private final AdminOperationMapper operations;
    private final AdminAccounts accounts;

    public AdminOperationRecorder(AdminOperationMapper operations, AdminAccounts accounts) {
        this.operations = operations;
        this.accounts = accounts;
    }

    @Transactional
    public ManagementOperations.Operation register(
            String actor, boolean elevated, String operation, String action, String target, String digest) {
        accounts.lockAdministration();
        var operator = accounts.authorize(actor, elevated, false);
        var row = new AdminOperationDO();
        row.setOperationId(operation);
        row.setOperatorId(Long.parseLong(operator.owner()));
        row.setAction(action);
        row.setTargetType(target == null ? "invites" : "user");
        row.setTargetId(target == null ? null : Long.parseLong(target));
        row.setRequestDigest(digest);
        row.setTargetService("warning".equals(action) ? "chat" : "user");
        operations.insertPendingOnDuplicate(row);
        var stored = operations.findWithTargetService(operation);
        if (stored == null) {
            throw AdminErrors.error(ProtocolError.NOT_FOUND, "Management operation not found");
        }
        var existing = new ManagementOperations.Operation(
                stored.getOperationId(),
                stored.getAction(),
                stored.getRequestDigest(),
                stored.getState(),
                stored.getErrorCode());
        if (!action.equals(existing.action()) || !digest.equals(existing.digest())) {
            throw AdminErrors.error(ProtocolError.IDEMPOTENCY_CONFLICT, "Management operation content differs");
        }
        return existing;
    }
}
