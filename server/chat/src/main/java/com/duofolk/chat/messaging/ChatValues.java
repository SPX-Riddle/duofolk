package com.duofolk.chat.messaging;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.protocol.ProtocolError;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ChatValues {
    private ChatValues() {}

    /** Runs the effect once the current transaction commits, or now outside a transaction; failures only log. */
    public static void afterCommit(Runnable effect) {
        Runnable guarded = () -> {
            try {
                effect.run();
            } catch (RuntimeException failure) {
                // The commit is final; the fanout scan and client synchronization repair a lost effect.
                LoggerFactory.getLogger(ChatValues.class).warn("Post-commit effect failed", failure);
            }
        };
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            guarded.run();
            return;
        }
        // afterCompletion, not afterCommit: an effect registered by another post-commit effect (a turn change
        // reported after its commit) is still called, while Spring would skip a late afterCommit registration.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) {
                    guarded.run();
                }
            }
        });
    }

    public static ApiException fail(String name) {
        return new ApiException(ErrorCode.fromCode(ProtocolError.valueOf(name).code), name);
    }

    public static long id(String value) {
        try {
            if (value == null || !value.matches("[1-9][0-9]{0,18}")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw fail("INVALID_ARGUMENT");
        }
    }

    public static long number(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    public static String digest(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static Map<String, Object> map(Object... pairs) {
        var result = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put((String) pairs[i], pairs[i + 1]);
        }
        return result;
    }

    public static void limit(int limit) {
        if (limit < 1 || limit > 100) {
            throw fail("INVALID_ARGUMENT");
        }
    }

    public static void requestId(String value) {
        if (value == null || value.isEmpty() || value.codePointCount(0, value.length()) > 64) {
            throw fail("INVALID_ARGUMENT");
        }
    }

    public static String text(String value, int min, int max) {
        if (value == null
                || value.codePointCount(0, value.length()) < min
                || value.codePointCount(0, value.length()) > max) {
            throw fail("INVALID_ARGUMENT");
        }
        return value;
    }

    public static String preview(String value, int max) {
        return value.substring(0, value.offsetByCodePoints(0, Math.min(max, value.codePointCount(0, value.length()))));
    }
}
