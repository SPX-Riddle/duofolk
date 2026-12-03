package com.duofolk.common.redis;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Locks a login subject after repeated failures. Failures are counted in a window that starts with the first
 * failure; reaching the limit replaces the counter with a lock of the same length. Both keys share a hash tag,
 * so the script runs in one Redis Cluster slot.
 */
public final class LoginLockout {
    private static final String FAILED = """
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('EXPIRE', KEYS[1], ARGV[2]) end
            if count >= tonumber(ARGV[1]) then
              redis.call('SET', KEYS[2], 'locked', 'EX', ARGV[2])
              redis.call('DEL', KEYS[1])
            end
            return count
            """;

    private final ScriptedRedis redis;
    private final String namespace;
    private final int maxFailures;
    private final Duration lock;

    /** Keys are {@code <namespace>:login-failures:{digest}} and {@code <namespace>:login-lock:{digest}}. */
    public LoginLockout(ScriptedRedis redis, String namespace, int maxFailures, Duration lock) {
        if (maxFailures < 1 || lock.toSeconds() < 1) {
            throw new IllegalArgumentException("Login lockout needs a positive limit and lock duration");
        }
        this.redis = Objects.requireNonNull(redis);
        this.namespace = Objects.requireNonNull(namespace);
        this.maxFailures = maxFailures;
        this.lock = lock;
    }

    /** The subject's lock and its current failure count, read in one script. */
    public record State(long lockedSeconds, long failures) {}

    /** Seconds until the subject may try again, rounded up; zero when it is not locked. */
    public long lockedSeconds(String subject) {
        return state(subject).lockedSeconds();
    }

    public State state(String subject) {
        List<String> values = redis.execute(r -> r.evalList("""
            local lock = redis.call('PTTL', KEYS[2])
            local failures = redis.call('GET', KEYS[1])
            return {tostring(lock), failures or '0'}
            """, keys(subject)));
        long remaining = values.isEmpty() ? -1 : Long.parseLong(values.getFirst());
        long failures = values.size() < 2 ? 0 : Long.parseLong(values.get(1));
        return new State(remaining <= 0 ? 0 : (remaining + 999) / 1000, failures);
    }

    public void failed(String subject) {
        redis.execute(
                r -> r.evalLong(FAILED, keys(subject), Integer.toString(maxFailures), Long.toString(lock.toSeconds())));
    }

    public void succeeded(String subject) {
        redis.execute(r -> r.template().delete(keys(subject)));
    }

    private List<String> keys(String subject) {
        String tag = "{" + CredentialDigest.of(subject) + "}";
        return List.of(namespace + ":login-failures:" + tag, namespace + ":login-lock:" + tag);
    }
}
