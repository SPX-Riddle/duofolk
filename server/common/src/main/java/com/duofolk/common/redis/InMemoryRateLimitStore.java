package com.duofolk.common.redis;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.PriorityQueue;

/** Per-process fallback used only while Redis is unavailable. */
public final class InMemoryRateLimitStore implements RateLimitStore {
    private final Map<String, Window> windows = new HashMap<>();
    private final PriorityQueue<Expiry> expirations = new PriorityQueue<>(Comparator.comparingLong(Expiry::at));

    @Override
    public synchronized long increment(String key, Instant now, long windowSeconds) {
        while (!expirations.isEmpty() && expirations.peek().at() <= now.getEpochSecond()) {
            Expiry expired = expirations.remove();
            Window current = windows.get(expired.key());
            if (current != null && current.expiresAt() == expired.at()) {
                windows.remove(expired.key());
            }
        }
        long window = Math.floorDiv(now.getEpochSecond(), windowSeconds);
        Window next = windows.compute(key, (ignored, current) -> {
            long end = (window + 1) * windowSeconds;
            if (current == null || current.expiresAt() != end) {
                expirations.add(new Expiry(key, end));
                return new Window(end, 1);
            }
            return new Window(end, current.count() + 1);
        });
        return next.count();
    }

    synchronized int retainedWindows() {
        return windows.size();
    }

    private record Window(long expiresAt, long count) {}

    private record Expiry(String key, long at) {}
}
