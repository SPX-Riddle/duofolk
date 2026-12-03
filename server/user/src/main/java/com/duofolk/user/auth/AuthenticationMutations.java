package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.user.account.UserAccount;
import com.duofolk.user.auth.model.AuthMutationState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;

/**
 * Coordinates three separate transactions around Redis. The intent, the guarded business change and
 * the finalization must commit independently so that a crash can be recovered from the durable intent.
 */
@Component
public class AuthenticationMutations {
    private static final Logger LOG = LoggerFactory.getLogger(AuthenticationMutations.class);
    private final AuthenticationMutationTransactions transactions;

    public AuthenticationMutations(AuthenticationMutationTransactions transactions) {
        this.transactions = transactions;
    }

    public void revoke(long userId, String operationId, String keepSession) {
        change(userId, operationId, keepSession, account -> {});
    }

    public void change(long userId, String operationId, String keepSession, Consumer<UserAccount> businessChange) {
        change(userId, operationId, keepSession, List.of(), businessChange);
    }

    /**
     * As {@link #change(long, String, String, Consumer)}, where the business change also writes the user rows of
     * {@code alsoLocked}: the commit locks them with the subject's row, in ID order, as its first statement.
     */
    public void change(
            long userId,
            String operationId,
            String keepSession,
            Collection<Long> alsoLocked,
            Consumer<UserAccount> businessChange) {
        prepare(userId, operationId, keepSession);
        try {
            transactions.commit(userId, operationId, alsoLocked, businessChange);
        } catch (RuntimeException failure) {
            // A timed-out commit may already be durable; only a still-prepared intent can be aborted.
            try {
                abortPrepared(userId, operationId, Instant.now().plusSeconds(31));
            } catch (RuntimeException recoveryNeeded) {
                LOG.warn("Authentication change requires recovery for {}", operationId, recoveryNeeded);
            }
            throw failure;
        }
        finish(userId, operationId);
    }

    void prepare(long userId, String operationId, String keepSession) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "Authentication mutation orchestration must start outside a database transaction");
        }
        if (operationId == null || !operationId.matches("[a-zA-Z0-9_-]{1,128}")) {
            throw new ApiException(ErrorCode.INVALID_ARGUMENT, "Invalid authentication operation ID");
        }
        String keepDigest = keepSession == null ? null : RedisSessionStore.digest(keepSession);
        transactions.prepare(userId, operationId, keepDigest);
    }

    void commit(long userId, String operationId) {
        transactions.commit(userId, operationId, List.of(), account -> {});
    }

    void finish(long userId, String operationId) {
        transactions.finish(userId, operationId);
    }

    public void recover(Instant now) {
        for (var mutation : transactions.recoverable(now.minusSeconds(30))) {
            try {
                if (mutation.getState() == AuthMutationState.COMMITTED) {
                    finish(mutation.getSubjectId(), mutation.getMutationId());
                } else {
                    abortPrepared(mutation.getSubjectId(), mutation.getMutationId(), now);
                }
            } catch (RuntimeException failure) {
                LOG.warn("Authentication recovery deferred for operation {}", mutation.getMutationId(), failure);
            }
        }
    }

    private void abortPrepared(long userId, String operationId, Instant now) {
        transactions.abortPrepared(userId, operationId, now);
    }
}
