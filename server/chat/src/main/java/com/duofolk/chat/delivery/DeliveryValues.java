package com.duofolk.chat.delivery;

import com.duofolk.chat.messaging.ChatValues;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Map;

import static com.duofolk.chat.messaging.ChatValues.map;

final class DeliveryValues {
    private static final Logger LOG = LoggerFactory.getLogger(DeliveryValues.class);
    /** An unacknowledged turn is sent again on the same connection after this many seconds. */
    static final int RESEND_SECONDS = 30;
    /** A ping may have been composed just before an acknowledgement was written. */
    static final int RECONCILE_GRACE_SECONDS = 10;

    private DeliveryValues() {}

    static void outsideTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Cross-owner coordination must run outside a business transaction");
        }
    }

    static void insideTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Turn mutation requires the owning conversation transaction");
        }
    }
    /** The control frame that tells an Agent to stop a turn. */
    static Map<String, Object> cancelFrame(long c, long t, Object reason) {
        return map(
                "type",
                "cancelTurn",
                "data",
                map(
                        "turnType",
                        "chat",
                        "conversationId",
                        Long.toString(c),
                        "turnId",
                        Long.toString(t),
                        "reason",
                        reason));
    }

    /** Pushes are best effort and must never see uncommitted state. */
    static void afterCommit(Runnable effect) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            effect.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    effect.run();
                } catch (RuntimeException failure) {
                    // The commit is final; delivery scans and client synchronization repair a lost push.
                    LOG.warn("Post-commit delivery effect failed", failure);
                }
            }
        });
    }

    static long sequence(Object value) {
        try {
            if (!(value instanceof String s) || !s.matches("[0-9]{1,19}")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(s);
        } catch (NumberFormatException failure) {
            throw ChatValues.fail("INVALID_MESSAGE");
        }
    }
}
