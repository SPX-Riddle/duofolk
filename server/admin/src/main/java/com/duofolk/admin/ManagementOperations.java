package com.duofolk.admin;

import com.duofolk.admin.dto.ManagementResult;
import com.duofolk.admin.entity.AdminOperationDO;
import com.duofolk.admin.mapper.AdminOperationMapper;
import com.duofolk.admin.model.AdminOperationState;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.protocol.ProtocolError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

@Service
public class ManagementOperations {
    private static final Logger LOG = LoggerFactory.getLogger(ManagementOperations.class);
    private final AdminOperationMapper operations;
    private final AdminOperationRecorder recorder;
    private final AdminAccounts accounts;
    private final ManagementBackend backend;

    public ManagementOperations(
            AdminOperationMapper operations,
            AdminOperationRecorder recorder,
            AdminAccounts accounts,
            ManagementBackend backend) {
        this.operations = operations;
        this.recorder = recorder;
        this.accounts = accounts;
        this.backend = backend;
    }

    public ManagementResult execute(
            String actor, String operation, String action, String target, Map<String, Object> request) {
        validateOperation(operation);
        boolean elevated = "agentLimit".equals(action);
        accounts.authorize(actor, elevated, false);
        // Canonical top-level ordering keeps a transport retry independent of JSON member order.
        var body = new TreeMap<String, Object>(request);
        body.put("operationId", operation);
        if (!"warning".equals(action)) {
            body.put("action", action);
        }
        String digest = AdminSessions.digest(JacksonDefaults.mapper().writeValueAsString(body));
        var existing = recorder.register(actor, elevated, operation, action, target, digest);
        if (existing.state() == AdminOperationState.FAILED) {
            throw new ApiException(
                    existing.error() == null ? ErrorCode.INTERNAL : ErrorCode.fromCode(existing.error()),
                    "Management operation previously failed");
        }
        if (existing.state() != AdminOperationState.PENDING) {
            return refresh(existing);
        }
        try {
            return complete(existing, backend.execute(action, body));
        } catch (ApiException error) {
            if (transientFailure(error)) {
                return new ManagementResult(operation, AdminOperationState.PENDING.value(), null, null, true);
            }
            operations.markFailedIfPending(operation, error.error().code());
            throw error;
        }
    }

    public ManagementResult status(String actor, String operation) {
        accounts.authorize(actor, false, false);
        validateOperation(operation);
        return refresh(row(operation));
    }

    private ManagementResult refresh(Operation operation) {
        if (operation.state() == AdminOperationState.FAILED) {
            return new ManagementResult(
                    operation.id(), AdminOperationState.FAILED.value(), operation.error(), null, false);
        }
        try {
            return complete(operation, backend.receipt(operation.action(), operation.id()));
        } catch (ApiException error) {
            if (transientFailure(error) || "NOT_FOUND".equals(error.error().name())) {
                if (operation.state() == AdminOperationState.COMPLETED) {
                    throw new ApiException(
                            ErrorCode.UNAVAILABLE, "Completed management receipt is temporarily unavailable");
                }
                operations.touchIfPending(operation.id());
                return new ManagementResult(operation.id(), operation.state().value(), null, null, true);
            }
            throw error;
        }
    }

    private ManagementResult complete(Operation operation, JsonNode result) {
        String stateValue = "warning".equals(operation.action())
                ? result.path("status").asText()
                : AdminOperationState.COMPLETED.value();
        AdminOperationState state = state(stateValue);
        if (state == null) {
            throw new ApiException(ErrorCode.UNAVAILABLE, "Invalid management receipt");
        }
        Integer error =
                state == AdminOperationState.FAILED ? result.path("errorCode").asInt(ErrorCode.INTERNAL.code()) : null;
        operations.completeIfPending(operation.id(), state, error);
        var current = row(operation.id());
        return new ManagementResult(operation.id(), current.state().value(), current.error(), result, false);
    }

    /**
     * Asks user or chat for the receipt of each pending operation, for up to three seconds. The rows come from one
     * statement; the receipts are one request each, as neither service offers a batch receipt.
     */
    public void recover() {
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        for (var pending : operations.findPendingWithTargetService()) {
            if (System.nanoTime() >= deadline) {
                break;
            }
            try {
                refresh(operation(pending));
            } catch (RuntimeException failure) {
                LOG.warn("Management receipt query deferred for {}", pending.getOperationId(), failure);
            }
        }
    }

    private Operation row(String operation) {
        var row = operations.findWithTargetService(operation);
        if (row == null) {
            throw AdminErrors.error(ProtocolError.NOT_FOUND, "Management operation not found");
        }
        return operation(row);
    }

    private static Operation operation(AdminOperationDO row) {
        return new Operation(
                row.getOperationId(), row.getAction(), row.getRequestDigest(), row.getState(), row.getErrorCode());
    }

    static void validateOperation(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_-]{1,100}")) {
            throw AdminErrors.invalid("Invalid operation ID");
        }
    }

    private static AdminOperationState state(String value) {
        for (AdminOperationState state : AdminOperationState.values()) {
            if (state.value().equals(value)) {
                return state;
            }
        }
        return null;
    }

    private static boolean transientFailure(ApiException error) {
        return Set.of("UNAVAILABLE", "AUTH_SERVICE_UNAVAILABLE", "INTERNAL")
                .contains(error.error().name());
    }

    record Operation(String id, String action, String digest, AdminOperationState state, Integer error) {}
}
