package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.AccountRecord;
import com.duofolk.common.redis.CredentialDigest;
import com.duofolk.common.redis.ScriptedRedis;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A session ID starts with its owner's user ID, so the guard and the session are read (and renewed)
 * atomically from the owner's {@link AccountRecord} with one call. Sessions and receipts are fields
 * with their own expiry. No credential plaintext is stored in Redis.
 */
@Component
public class RedisSessionStore implements SessionStore {
    private final Duration sessionIdleTimeout;
    /** A receipt outlives every session the operation could have revoked. */
    private final Duration receiptTtl;

    private final ScriptedRedis scripts;
    private final StringRedisTemplate redis;
    private final JsonMapper json = JacksonDefaults.mapper();

    @Autowired
    public RedisSessionStore(ScriptedRedis redis, @Value("${duofolk.auth.session-days}") int days) {
        this(redis, Duration.ofDays(days));
    }

    public RedisSessionStore(ScriptedRedis redis, Duration sessionIdleTimeout) {
        this.sessionIdleTimeout = sessionIdleTimeout;
        this.receiptTtl = sessionIdleTimeout.plusDays(1);
        this.redis = redis.template();
        this.scripts = redis;
    }

    public Duration sessionIdleTimeout() {
        return sessionIdleTimeout;
    }

    @Override
    public String create(SessionRecord session, long authorizationVersion, Duration ttl) {
        var value = new StoredSession(
                session.userId(),
                null,
                session.authorizationVersion(),
                session.createdAt().toEpochMilli(),
                session.lastActiveAt().toEpochMilli(),
                session.expiresAt().toEpochMilli());
        String result = scripts.execute(r -> scripts.evalString(
                """
            local guard = redis.call('HGET', KEYS[1], 'guard')
            local generation
            if guard then
              if string.sub(guard, 1, 8) == 'pending:' then return '' end
              if string.sub(guard, 1, string.len(ARGV[2])) ~= ARGV[2] then return '' end
              generation = guard
            else
              generation = ARGV[1]
              redis.call('HSET', KEYS[1], 'guard', generation)
            end
            local session = cjson.decode(ARGV[4])
            session.generation = generation
            if redis.call('HSETNX', KEYS[1], ARGV[3], cjson.encode(session)) == 0 then return '' end
            redis.call('HPEXPIREAT', KEYS[1], ARGV[5], 'FIELDS', 1, ARGV[3])
            return generation
            """,
                List.of(key(session.userId())),
                newGuard(authorizationVersion),
                "active:" + authorizationVersion + ":",
                AccountRecord.SESSION + digest(session.sessionId()),
                json.writeValueAsString(value),
                Long.toString(value.expiresAt())));
        if (result == null || result.isEmpty()) {
            throw unavailable();
        }
        return result;
    }

    @Override
    public String prepare(String owner, long version, Duration ttl) {
        String candidate = newGuard(version);
        String result = scripts.execute(
                r -> scripts.evalString("""
            local guard = redis.call('HGET', KEYS[1], 'guard')
            if not guard then
              redis.call('HSET', KEYS[1], 'guard', ARGV[1])
              return ARGV[1]
            end
            if string.sub(guard, 1, string.len(ARGV[2])) ~= ARGV[2] then return '' end
            return guard
            """, List.of(key(owner)), candidate, "active:" + version + ":"));
        if (result == null || result.isEmpty()) {
            throw unavailable();
        }
        return result;
    }

    @Override
    public void put(SessionRecord session) {
        String digest = digest(session.sessionId());
        var value = new StoredSession(
                session.userId(),
                session.generation(),
                session.authorizationVersion(),
                session.createdAt().toEpochMilli(),
                session.lastActiveAt().toEpochMilli(),
                session.expiresAt().toEpochMilli());
        boolean created = scripts.execute(r -> Long.valueOf(1)
                .equals(scripts.evalLong(
                        """
            if redis.call('HGET', KEYS[1], 'guard') ~= ARGV[1] then return 0 end
            if redis.call('HSETNX', KEYS[1], ARGV[2], ARGV[3]) == 0 then return 0 end
            redis.call('HPEXPIREAT', KEYS[1], ARGV[4], 'FIELDS', 1, ARGV[2])
            return 1
            """,
                        List.of(key(session.userId())),
                        session.generation(),
                        AccountRecord.SESSION + digest,
                        json.writeValueAsString(value),
                        Long.toString(value.expiresAt()))));
        if (!created) {
            throw unavailable();
        }
    }

    @Override
    public Optional<SessionRecord> get(String rawSession) {
        String owner = owner(rawSession);
        return owner == null ? Optional.empty() : read(rawSession, owner, digest(rawSession), null);
    }

    @Override
    public Optional<SessionRecord> touch(String rawSession, Instant now, Duration ttl) {
        String owner = owner(rawSession);
        return owner == null ? Optional.empty() : read(rawSession, owner, digest(rawSession), now.plus(ttl));
    }

    public Optional<SessionRecord> getByDigest(String owner, String digest) {
        return read(null, owner, digest, null);
    }

    /** A session read of an active request and the rate-limit count it consumed, from one script. */
    public record LimitedSession(SessionRecord session, long count) {}

    /**
     * Reads and renews a live session and counts the request in {@code rateKey}, in one script. Both keys
     * carry the owner's ID as their hash tag, so the script stays in one Redis Cluster slot. A session
     * that fails validation is not counted.
     */
    public Optional<LimitedSession> touchLimited(
            String rawSession, Instant now, Duration ttl, String rateKey, long windowMillis) {
        String owner = owner(rawSession);
        if (owner == null) {
            return Optional.empty();
        }
        long nowMillis = now.toEpochMilli();
        List<String> result = scripts.execute(r -> scripts.evalList(
                """
            local guard = redis.call('HGET', KEYS[1], 'guard')
            if not guard then return {} end
            if string.sub(guard,1,8) == 'pending:' then return {'pending'} end
            local value = redis.call('HGET', KEYS[1], ARGV[1])
            if not value then return {} end
            local session = cjson.decode(value)
            if session.generation ~= guard or session.expiresAt <= tonumber(ARGV[2]) then return {} end
            session.lastActiveAt = tonumber(ARGV[2])
            session.expiresAt = tonumber(ARGV[3])
            value = cjson.encode(session)
            redis.call('HSET', KEYS[1], ARGV[1], value)
            redis.call('HPEXPIREAT', KEYS[1], ARGV[3], 'FIELDS', 1, ARGV[1])
            local count = redis.call('INCR', KEYS[2])
            if count == 1 then redis.call('PEXPIRE', KEYS[2], ARGV[4]) end
            return {value, tostring(count)}
            """,
                List.of(key(owner), rateKey),
                AccountRecord.SESSION + digest(rawSession),
                Long.toString(nowMillis),
                Long.toString(now.plus(ttl).toEpochMilli()),
                Long.toString(Math.max(1, windowMillis))));
        if (result.isEmpty()) {
            return Optional.empty();
        }
        if ("pending".equals(result.getFirst())) {
            throw unavailable();
        }
        try {
            var value = json.readValue(result.getFirst(), StoredSession.class);
            if (!owner.equals(value.userId())) {
                throw unavailable();
            }
            return Optional.of(new LimitedSession(session(rawSession, owner, value), Long.parseLong(result.get(1))));
        } catch (JacksonException | IndexOutOfBoundsException | NumberFormatException invalid) {
            throw unavailable();
        }
    }

    private static SessionRecord session(String rawSession, String owner, StoredSession value) {
        return new SessionRecord(
                rawSession,
                owner,
                value.generation(),
                value.authorizationVersion(),
                Instant.ofEpochMilli(value.createdAt()),
                Instant.ofEpochMilli(value.lastActiveAt()),
                Instant.ofEpochMilli(value.expiresAt()));
    }

    /** Reads a valid session and, when {@code renewUntil} is set, extends it in the same script. */
    private Optional<SessionRecord> read(String rawSession, String owner, String digest, Instant renewUntil) {
        long now = Instant.now().toEpochMilli();
        String until = renewUntil == null ? "" : Long.toString(renewUntil.toEpochMilli());
        List<String> result = scripts.execute(r ->
                scripts.evalList("""
            local guard = redis.call('HGET', KEYS[1], 'guard')
            if not guard then return {} end
            if string.sub(guard,1,8) == 'pending:' then return {'pending'} end
            local value = redis.call('HGET', KEYS[1], ARGV[1])
            if not value then return {} end
            local session = cjson.decode(value)
            if session.generation ~= guard or session.expiresAt <= tonumber(ARGV[2]) then return {} end
            if ARGV[3] ~= '' then
              session.lastActiveAt = tonumber(ARGV[2])
              session.expiresAt = tonumber(ARGV[3])
              value = cjson.encode(session)
              redis.call('HSET', KEYS[1], ARGV[1], value)
              redis.call('HPEXPIREAT', KEYS[1], ARGV[3], 'FIELDS', 1, ARGV[1])
            end
            return {value}
            """, List.of(key(owner)), AccountRecord.SESSION + digest, Long.toString(now), until));
        if (result.isEmpty()) {
            return Optional.empty();
        }
        if ("pending".equals(result.getFirst())) {
            throw unavailable();
        }
        try {
            var value = json.readValue(result.getFirst(), StoredSession.class);
            if (!owner.equals(value.userId())) {
                throw unavailable();
            }
            return Optional.of(new SessionRecord(
                    rawSession,
                    owner,
                    value.generation(),
                    value.authorizationVersion(),
                    Instant.ofEpochMilli(value.createdAt()),
                    Instant.ofEpochMilli(value.lastActiveAt()),
                    Instant.ofEpochMilli(value.expiresAt())));
        } catch (JacksonException invalid) {
            throw unavailable();
        }
    }

    @Override
    public boolean renew(String rawSession, String generation, Instant now, Duration ttl) {
        String owner = owner(rawSession);
        return owner != null && renewByDigest(owner, digest(rawSession), generation, now, ttl);
    }

    public boolean renewByDigest(String owner, String digest, String generation, Instant now, Duration ttl) {
        return scripts.execute(r -> Long.valueOf(1)
                .equals(scripts.evalLong(
                        """
            if redis.call('HGET', KEYS[1], 'guard') ~= ARGV[1] then return 0 end
            local value = redis.call('HGET', KEYS[1], ARGV[2])
            if not value then return 0 end
            local session = cjson.decode(value)
            if session.generation ~= ARGV[1] or session.expiresAt <= tonumber(ARGV[3]) then return 0 end
            session.lastActiveAt = tonumber(ARGV[3])
            session.expiresAt = tonumber(ARGV[4])
            redis.call('HSET', KEYS[1], ARGV[2], cjson.encode(session))
            redis.call('HPEXPIREAT', KEYS[1], ARGV[4], 'FIELDS', 1, ARGV[2])
            return 1
            """,
                        List.of(key(owner)),
                        generation,
                        AccountRecord.SESSION + digest,
                        Long.toString(now.toEpochMilli()),
                        Long.toString(now.plus(ttl).toEpochMilli()))));
    }

    @Override
    public void delete(String rawSession) {
        String owner = owner(rawSession);
        if (owner == null) {
            return;
        }
        scripts.execute(r -> redis.opsForHash().delete(key(owner), AccountRecord.SESSION + digest(rawSession)));
    }

    String guard(String owner) {
        return scripts.execute(r -> (String) redis.opsForHash().get(key(owner), AccountRecord.GUARD));
    }

    boolean block(String owner, String operationId, String previous) {
        return scripts.execute(r -> Long.valueOf(1)
                .equals(scripts.evalLong(
                        """
            if redis.call('HEXISTS', KEYS[1], ARGV[3]) == 1 then return 0 end
            local current = redis.call('HGET', KEYS[1], 'guard') or ''
            if current == ARGV[1] then return 1 end
            if current ~= ARGV[2] then return 0 end
            redis.call('HSET', KEYS[1], 'guard', ARGV[1])
            return 1
            """,
                        List.of(key(owner)),
                        "pending:" + operationId,
                        previous,
                        AccountRecord.RECEIPT + operationId)));
    }

    boolean finish(String owner, String operationId, String previous, String next, long version, String keepDigest) {
        return scripts.execute(r -> Long.valueOf(1)
                .equals(scripts.evalLong(
                        """
            local function mark(state)
              redis.call('HSET', KEYS[1], ARGV[8], state)
              redis.call('HPEXPIRE', KEYS[1], ARGV[7], 'FIELDS', 1, ARGV[8])
            end
            local receipt = redis.call('HGET', KEYS[1], ARGV[8])
            if receipt == 'completed' then return 1 end
            if receipt == 'aborted' then return 0 end
            local current = redis.call('HGET', KEYS[1], 'guard')
            if current == ARGV[3] then
              mark('completed')
              return 1
            end
            if current and current ~= ARGV[1] then return 0 end
            local kept = nil
            if current and ARGV[5] ~= '' then
              local value = redis.call('HGET', KEYS[1], ARGV[5])
              if value then
                local session = cjson.decode(value)
                if session.generation == ARGV[2] and session.expiresAt > tonumber(ARGV[6]) then kept = session end
              end
            end
            for _, field in ipairs(redis.call('HKEYS', KEYS[1])) do
              if string.sub(field, 1, 2) == 's:' then redis.call('HDEL', KEYS[1], field) end
            end
            redis.call('HSET', KEYS[1], 'guard', ARGV[3])
            mark('completed')
            if kept then
              kept.generation = ARGV[3]; kept.authorizationVersion = tonumber(ARGV[4])
              redis.call('HSET', KEYS[1], ARGV[5], cjson.encode(kept))
              redis.call('HPEXPIREAT', KEYS[1], string.format('%.0f', kept.expiresAt), 'FIELDS', 1, ARGV[5])
            end
            return 1
            """,
                        List.of(key(owner)),
                        "pending:" + operationId,
                        previous,
                        next,
                        Long.toString(version),
                        keepDigest == null ? "" : AccountRecord.SESSION + keepDigest,
                        Long.toString(Instant.now().toEpochMilli()),
                        millis(receiptTtl),
                        AccountRecord.RECEIPT + operationId)));
    }

    void rollback(String owner, String operationId, String previous) {
        scripts.execute(r -> scripts.evalLong(
                """
            if redis.call('HGET', KEYS[1], ARGV[4]) == 'completed' then return 0 end
            redis.call('HSET', KEYS[1], ARGV[4], 'aborted')
            redis.call('HPEXPIRE', KEYS[1], ARGV[3], 'FIELDS', 1, ARGV[4])
            if redis.call('HGET', KEYS[1], 'guard') ~= ARGV[1] then return 0 end
            if ARGV[2] == '' then redis.call('HDEL', KEYS[1], 'guard')
            else redis.call('HSET', KEYS[1], 'guard', ARGV[2]) end
            return 1
            """,
                List.of(key(owner)),
                "pending:" + operationId,
                previous,
                millis(receiptTtl),
                AccountRecord.RECEIPT + operationId));
    }

    static String key(String owner) {
        if (owner == null || !owner.matches("[0-9]{1,19}")) {
            throw unavailable();
        }
        return AccountRecord.key(owner);
    }

    static String digest(String raw) {
        return CredentialDigest.of(raw);
    }

    static String newGuard(long version) {
        return "active:" + version + ":" + UUID.randomUUID();
    }

    /** The owner prefix of a session ID ({@code <userId>.<random>}); null for any other value. */
    static String owner(String rawSession) {
        int dot = rawSession == null ? -1 : rawSession.indexOf('.');
        String owner = dot > 0 ? rawSession.substring(0, dot) : null;
        return owner != null && owner.matches("[0-9]{1,19}") ? owner : null;
    }

    private static String millis(Duration value) {
        return Long.toString(value.toMillis());
    }

    public static ApiException unavailable() {
        return new ApiException(ErrorCode.AUTH_SERVICE_UNAVAILABLE, "Authentication is temporarily unavailable");
    }

    private record StoredSession(
            String userId,
            String generation,
            long authorizationVersion,
            long createdAt,
            long lastActiveAt,
            long expiresAt) {}
}
