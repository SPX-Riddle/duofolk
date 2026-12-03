package com.duofolk.common.redis;

/**
 * The single Redis hash per user, {@code user:{id}}. The user service writes the guard, sessions,
 * receipts and the Agent's authentication entry; chat reads them on every frame and writes its own
 * fields. Fields that expire carry a field-level expiry, so the key itself never expires.
 */
public final class AccountRecord {
    /** {@code active:<authVersion>:<generation>}, or {@code pending:<operationId>} while sessions are revoked. */
    public static final String GUARD = "guard";
    /** Prefix of a human session field; the rest is the session credential's digest. */
    public static final String SESSION = "s:";
    /** Prefix of a revocation receipt field; the rest is the operation ID. */
    public static final String RECEIPT = "op:";
    /** An Agent's credential digest, status and its owner's status, versioned by both status versions. */
    public static final String AGENT = "agent";
    /** Prefix of a connection's route field, written by chat; the rest is the connection ID. */
    public static final String ROUTE = "r:";

    private AccountRecord() {}

    public static String key(String userId) {
        if (userId == null || !userId.matches("[0-9]{1,19}")) {
            throw new IllegalArgumentException("Invalid user ID");
        }
        return "user:{" + userId + "}";
    }

    /** The change stream of a human user, in the same slot as the record. */
    public static String inbox(String userId) {
        return key(userId) + ":inbox";
    }
}
