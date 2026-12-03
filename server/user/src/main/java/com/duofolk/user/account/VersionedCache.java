package com.duofolk.user.account;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.RedisCalls;
import com.duofolk.common.redis.ScriptedRedis;
import io.lettuce.core.KeyValue;
import io.lettuce.core.RedisException;
import io.lettuce.core.ScriptOutputType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.ReturnType;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

/**
 * Redis entries of data derived from two database versions that only increase. A write is applied
 * only when neither version goes back. A change writes a marker (an entry without data) with its new
 * versions inside its transaction, before the commit, so a fill that read the database earlier is
 * rejected; if the marker cannot be written, the change fails instead of leaving stale data. An entry
 * is either a key or, when a field is given, a field of a hash with its own expiry.
 *
 * <p>Several keys are read, filled and fenced with one command per key sent back to back on the shared
 * connection: one Redis round trip holds every object of a batch, and each command stays in the slot of
 * its own key.
 */
@Component
public class VersionedCache {
    private static final Logger LOG = LoggerFactory.getLogger(VersionedCache.class);
    private static final String WRITE = """
            local field = ARGV[6]
            local current
            if field == '' then current = redis.call('GET', KEYS[1])
            else current = redis.call('HGET', KEYS[1], field) end
            if current then
              local c = cjson.decode(current)
              local a, b = tonumber(ARGV[1]), tonumber(ARGV[2])
              if a < c.a or b < c.b then return 0 end
              if a == c.a and b == c.b and (c.data ~= nil or ARGV[4] == '0') then return 0 end
            end
            if field == '' then
              redis.call('SET', KEYS[1], ARGV[3], 'PX', ARGV[5])
            else
              redis.call('HSET', KEYS[1], field, ARGV[3])
              redis.call('HPEXPIRE', KEYS[1], ARGV[5], 'FIELDS', 1, field)
            end
            return 1
            """;
    private static final byte[] WRITE_BYTES = WRITE.getBytes(StandardCharsets.UTF_8);
    private final ScriptedRedis redis;
    private final JsonMapper json = JacksonDefaults.mapper();

    public VersionedCache(ScriptedRedis redis) {
        this.redis = redis;
    }

    /** The Redis client these entries live in, for scripts that must read one entry together with another key. */
    public ScriptedRedis scripted() {
        return redis;
    }

    /** One entry to fill or fence; {@code data} null marks a change without data. */
    public record Entry(String key, String field, long a, long b, Map<String, Object> data) {
        public static Entry of(String key, long a, long b, Map<String, Object> data) {
            return new Entry(key, null, a, b, data);
        }

        public static Entry of(String key, String field, long a, long b, Map<String, Object> data) {
            return new Entry(key, field, a, b, data);
        }
    }

    /** A stored entry with its versions; {@code data} is null for a marker. */
    public record Versioned(long a, long b, Map<String, Object> data) {}

    /** A marker to write with its own expiry, so markers of several caches go in one round trip. */
    public record Fence(Entry entry, Duration ttl) {
        public static Fence of(String key, long a, long b, Duration ttl) {
            return new Fence(Entry.of(key, a, b, null), ttl);
        }

        public static Fence of(String key, String field, long a, long b, Duration ttl) {
            return new Fence(Entry.of(key, field, a, b, null), ttl);
        }
    }

    /** The cached data, or null when the database must answer (missing, marker or Redis unavailable). */
    public Map<String, Object> get(String key) {
        return get(key, null);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> get(String key, String field) {
        try {
            String value = redis.execute(r -> field == null
                    ? r.template().opsForValue().get(key)
                    : (String) r.template().opsForHash().get(key, field));
            return data(value);
        } catch (RuntimeException unavailable) {
            LOG.warn("Cache read failed for {}", key, unavailable);
            return null;
        }
    }

    /** The data of every key that holds an entry, read in one round trip; markers and misses are absent. */
    public Map<String, Map<String, Object>> getAll(Collection<String> keys) {
        var unique = new ArrayList<>(new LinkedHashSet<>(keys));
        if (unique.isEmpty()) {
            return Map.of();
        }
        List<Object> values;
        try {
            values = RedisCalls.concurrently(
                    redis.template(), unique, (commands, key) -> commands.get(RedisCalls.bytes(key)));
        } catch (RuntimeException unavailable) {
            LOG.warn("Cache read failed for {} keys", unique.size(), unavailable);
            return Map.of();
        }
        var result = new LinkedHashMap<String, Map<String, Object>>();
        for (int index = 0; index < unique.size(); index++) {
            var data = data(RedisCalls.text(values.get(index)));
            if (data != null) {
                result.put(unique.get(index), data);
            }
        }
        return result;
    }

    /**
     * The entries of the given fields of each hash with their versions, one HMGET per hash in one round trip.
     * Missing fields are absent; nothing is returned when Redis is unavailable, so the database answers.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Map<String, Versioned>> getFields(Map<String, List<String>> fields) {
        if (fields.isEmpty()) {
            return Map.of();
        }
        var keys = new ArrayList<>(fields.keySet());
        List<Object> values;
        try {
            values = RedisCalls.concurrently(
                    redis.template(),
                    keys,
                    (commands, key) -> commands.hmget(
                            RedisCalls.bytes(key),
                            fields.get(key).stream().map(RedisCalls::bytes).toArray(byte[][]::new)));
        } catch (RuntimeException unavailable) {
            LOG.warn("Cache read failed for {} keys", keys.size(), unavailable);
            return Map.of();
        }
        var result = new LinkedHashMap<String, Map<String, Versioned>>();
        for (int index = 0; index < keys.size(); index++) {
            var entries = new LinkedHashMap<String, Versioned>();
            for (var pair : (List<KeyValue<byte[], byte[]>>) values.get(index)) {
                if (pair.hasValue()) {
                    var stored = json.readValue(RedisCalls.text(pair.getValue()), Map.class);
                    var data = stored.get("data");
                    entries.put(
                            RedisCalls.text(pair.getKey()),
                            new Versioned(
                                    ((Number) stored.get("a")).longValue(),
                                    ((Number) stored.get("b")).longValue(),
                                    data instanceof Map<?, ?> map ? (Map<String, Object>) map : null));
                }
            }
            result.put(keys.get(index), entries);
        }
        return result;
    }

    /** Stores data read at versions {@code a} and {@code b}; a failed fill only costs a database read. */
    public void fill(String key, long a, long b, Map<String, Object> data, Duration ttl) {
        fill(key, null, a, b, data, ttl);
    }

    public void fill(String key, String field, long a, long b, Map<String, Object> data, Duration ttl) {
        try {
            write(key, field, a, b, data, ttl);
        } catch (RuntimeException unavailable) {
            LOG.warn("Cache write failed for {}", key, unavailable);
        }
    }

    /** Fills every entry in one round trip; a failed fill only costs a database read. */
    public void fillAll(List<Entry> entries, Duration ttl) {
        try {
            writeAll(entries.stream().map(entry -> new Fence(entry, ttl)).toList());
        } catch (RuntimeException unavailable) {
            LOG.warn("Cache write failed for {} entries", entries.size(), unavailable);
        }
    }

    /** Marks a change at its new versions; call inside the changing transaction and let failures abort it. */
    public void fence(String key, long a, long b, Duration ttl) {
        fence(key, null, a, b, ttl);
    }

    public void fence(String key, String field, long a, long b, Duration ttl) {
        write(key, field, a, b, null, ttl);
    }

    /** Fences every entry in one round trip; a failure aborts the change that called it. */
    public void fenceAll(List<Entry> entries, Duration ttl) {
        writeAll(entries.stream().map(entry -> new Fence(entry, ttl)).toList());
    }

    /** Writes markers of any number of caches in one round trip; a failure aborts the change that called it. */
    public void fenceAll(Collection<Fence> fences) {
        writeAll(List.copyOf(fences));
    }

    private void writeAll(List<Fence> fences) {
        if (fences.isEmpty()) {
            return;
        }
        redis.execute(r -> translated(() -> RedisCalls.concurrently(
                r.template(),
                fences,
                (commands, fence) -> commands.eval(
                        WRITE_BYTES,
                        ScriptOutputType.INTEGER,
                        new byte[][] {RedisCalls.bytes(fence.entry().key())},
                        arguments(fence.entry(), fence.ttl())))));
    }

    private void write(String key, String field, long a, long b, Map<String, Object> data, Duration ttl) {
        redis.execute(r -> translated(() -> r.template().execute((RedisCallback<Object>)
                connection -> script(connection, new Entry(key, field, a, b, data), ttl))));
    }

    /**
     * One entry and a batch fail alike: whatever the client threw (Spring's translation, Lettuce's own exception or
     * a failed future) becomes a Redis failure, which {@link ScriptedRedis} reports as the service's retryable error.
     */
    private static <T> T translated(Supplier<T> call) {
        try {
            return call.get();
        } catch (RedisException | CompletionException failure) {
            throw new RedisSystemException("Cache write failed", failure);
        }
    }

    private Object script(RedisConnection connection, Entry entry, Duration ttl) {
        var arguments = arguments(entry, ttl);
        var keysAndArgs = new byte[(1 + arguments.length)][];
        keysAndArgs[0] = RedisCalls.bytes(entry.key());
        System.arraycopy(arguments, 0, keysAndArgs, 1, arguments.length);
        return connection.scriptingCommands().eval(WRITE_BYTES, ReturnType.INTEGER, 1, keysAndArgs);
    }

    private byte[][] arguments(Entry entry, Duration ttl) {
        var value = new LinkedHashMap<String, Object>();
        value.put("a", entry.a());
        value.put("b", entry.b());
        if (entry.data() != null) {
            value.put("data", entry.data());
        }
        return new byte[][] {
            RedisCalls.bytes(Long.toString(entry.a())),
            RedisCalls.bytes(Long.toString(entry.b())),
            RedisCalls.bytes(json.writeValueAsString(value)),
            RedisCalls.bytes(entry.data() == null ? "0" : "1"),
            RedisCalls.bytes(Long.toString(ttl.toMillis())),
            RedisCalls.bytes(entry.field() == null ? "" : entry.field())
        };
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> data(String value) {
        if (value == null) {
            return null;
        }
        Object data = json.readValue(value, Map.class).get("data");
        return data instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }
}
