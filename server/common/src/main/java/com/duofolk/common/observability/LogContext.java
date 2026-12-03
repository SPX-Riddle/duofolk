package com.duofolk.common.observability;

public final class LogContext implements AutoCloseable {
    private static final ThreadLocal<Values> CURRENT = new ThreadLocal<>();
    private final Values previous;

    private LogContext(Values previous) {
        this.previous = previous;
    }

    public static LogContext open(String traceId, String uid) {
        Values previous = CURRENT.get();
        CURRENT.set(new Values(traceId, uid));
        return new LogContext(previous);
    }

    public static String traceId() {
        Values v = CURRENT.get();
        return v == null ? null : v.traceId;
    }

    public static String uid() {
        Values v = CURRENT.get();
        return v == null ? null : v.uid;
    }

    @Override
    public void close() {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }

    private record Values(String traceId, String uid) {}
}
