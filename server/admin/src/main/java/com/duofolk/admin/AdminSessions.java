package com.duofolk.admin;

import com.duofolk.admin.dto.AdminView;
import com.duofolk.admin.model.AdminRole;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.CredentialDigest;
import com.duofolk.common.redis.ScriptedRedis;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** All authorization is Redis-only; the cross-slot locator never grants access. */
@Component
public class AdminSessions {
    private final Duration lifetime;
    /** The account guard outlives every session it protects. */
    private final long guardMillis;

    private final ScriptedRedis redis;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public AdminSessions(ScriptedRedis redis, @Value("${duofolk.admin.session-hours}") int hours) {
        this(redis, Duration.ofHours(hours));
    }

    public AdminSessions(ScriptedRedis redis, Duration lifetime) {
        this(redis, lifetime, Clock.systemUTC());
    }

    AdminSessions(ScriptedRedis redis, Duration lifetime, Clock clock) {
        if (lifetime.isNegative() || lifetime.isZero()) {
            throw new IllegalArgumentException("Invalid admin session lifetime");
        }
        this.lifetime = lifetime;
        this.guardMillis = lifetime.plusHours(1).toMillis();
        this.redis = redis;
        this.clock = clock;
    }

    public Duration lifetime() {
        return lifetime;
    }

    Issued issue(AdminAccount account) {
        String owner = Long.toString(account.id());
        String guard = redis.execute(c -> c.evalString(
                """
            local current = redis.call('GET', KEYS[1])
            if not current then
              redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[3])
              return ARGV[1]
            end
            if string.sub(current,1,string.len(ARGV[2])) ~= ARGV[2] then return '' end
            redis.call('PEXPIRE', KEYS[1], ARGV[3])
            return current
            """,
                List.of(guardKey(owner)),
                newGuard(account.version()),
                "active:" + account.version() + ":",
                Long.toString(guardMillis)));
        if (guard == null || guard.isEmpty()) {
            throw AdminErrors.unavailable();
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String digest = digest(raw);
        long expires = clock.instant().plus(lifetime).toEpochMilli();
        var session = new Session(
                owner, digest, guard, account.username(), account.role(), account.mustChangePassword(), expires);
        Long inserted = redis.execute(c -> c.evalLong(
                """
            if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
            return redis.call('SET', KEYS[2], ARGV[2], 'PX', ARGV[3], 'NX') and 1 or 0
            """,
                List.of(sessionKeys(owner, digest)),
                guard,
                JacksonDefaults.mapper().writeValueAsString(session),
                Long.toString(lifetime.toMillis())));
        if (!Long.valueOf(1).equals(inserted)) {
            throw AdminErrors.unavailable();
        }
        redis.execute(c -> {
            c.template().opsForValue().set(lookup(digest), owner, lifetime);
            return null;
        });
        return new Issued(raw, session);
    }

    public Session require(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 512) {
            throw new ApiException(ErrorCode.AUTH_REQUIRED, "Administrator session required");
        }
        return requireDigest(digest(raw));
    }

    public Session requireDigest(String digest) {
        if (digest == null || !digest.matches("[a-f0-9]{64}")) {
            throw new ApiException(ErrorCode.AUTH_REQUIRED, "Administrator session required");
        }
        String owner = redis.execute(c -> c.template().opsForValue().get(lookup(digest)));
        if (owner == null) {
            throw new ApiException(ErrorCode.AUTH_REQUIRED, "Administrator session expired");
        }
        String value = redis.execute(
                c -> c.evalString("""
            local guard = redis.call('GET', KEYS[1])
            if not guard then return '' end
            if string.sub(guard,1,8) == 'pending:' then return 'pending' end
            local value = redis.call('GET', KEYS[2])
            if not value then return '' end
            local session = cjson.decode(value)
            if session.guard ~= guard or session.expiresAt <= tonumber(ARGV[1]) then return '' end
            return value
            """, List.of(sessionKeys(owner, digest)), Long.toString(clock.millis())));
        if ("pending".equals(value)) {
            throw AdminErrors.unavailable();
        }
        if (value == null || value.isEmpty()) {
            throw new ApiException(ErrorCode.AUTH_REQUIRED, "Administrator session expired");
        }
        try {
            Session session = JacksonDefaults.mapper().readValue(value, Session.class);
            if (!owner.equals(session.owner()) || !digest.equals(session.digest())) {
                throw AdminErrors.unavailable();
            }
            return session;
        } catch (JacksonException malformed) {
            throw AdminErrors.unavailable();
        }
    }

    public void logout(String digest) {
        String owner = redis.execute(c -> c.template().opsForValue().get(lookup(digest)));
        if (owner != null) {
            redis.execute(c -> c.template().delete(sessionKeys(owner, digest)[1]));
        }
        redis.execute(c -> c.template().delete(lookup(digest)));
    }

    String guard(long id) {
        return Objects.toString(redis.execute(c -> c.template().opsForValue().get(guardKey(Long.toString(id)))), "");
    }

    boolean block(long id, String operation, String previous) {
        return Long.valueOf(1)
                .equals(redis.execute(
                        c -> c.evalLong("""
            if redis.call('EXISTS', KEYS[2]) == 1 then return 0 end
            local current = redis.call('GET', KEYS[1]) or ''
            if current == ARGV[1] then return 1 end
            if current ~= ARGV[2] then return 0 end
            redis.call('SET', KEYS[1], ARGV[1])
            return 1
            """, List.of(mutationKeys(id, operation)), "pending:" + operation, previous)));
    }

    boolean finish(long id, String operation, String previous, String next, String keepDigest) {
        String[] keys = {
            guardKey(Long.toString(id)),
            receiptKey(id, operation),
            sessionKeys(Long.toString(id), keepDigest == null ? "none" : keepDigest)[1]
        };
        return Long.valueOf(1)
                .equals(redis.execute(c -> c.evalLong(
                        """
            local receipt = redis.call('GET', KEYS[2])
            if receipt == 'completed' then return 1 end
            if receipt == 'aborted' then return 0 end
            local current = redis.call('GET', KEYS[1])
            if current and current ~= ARGV[1] and current ~= ARGV[3] then return 0 end
            if current == ARGV[1] and ARGV[4] ~= '' then
              local value = redis.call('GET', KEYS[3])
              if value then
                local session = cjson.decode(value)
                if session.guard == ARGV[2] and session.expiresAt > tonumber(ARGV[5]) then
                  session.guard = ARGV[3]; session.mustChangePassword = false
                  redis.call('SET', KEYS[3], cjson.encode(session), 'KEEPTTL')
                end
              end
            end
            redis.call('SET', KEYS[1], ARGV[3], 'PX', ARGV[6])
            redis.call('SET', KEYS[2], 'completed', 'PX', ARGV[6])
            return 1
            """,
                        List.of(keys),
                        "pending:" + operation,
                        previous,
                        next,
                        Objects.toString(keepDigest, ""),
                        Long.toString(clock.millis()),
                        Long.toString(guardMillis))));
    }

    void abort(long id, String operation, String previous) {
        redis.execute(c -> c.evalLong(
                """
            if redis.call('GET', KEYS[2]) == 'completed' then return 0 end
            redis.call('SET', KEYS[2], 'aborted', 'PX', ARGV[3])
            if redis.call('GET', KEYS[1]) == ARGV[1] then
              if ARGV[2] == '' then redis.call('DEL', KEYS[1])
              else redis.call('SET', KEYS[1], ARGV[2], 'PX', ARGV[3]) end
            end
            return 1
            """,
                List.of(mutationKeys(id, operation)),
                "pending:" + operation,
                previous,
                Long.toString(guardMillis)));
    }

    static String digest(String raw) {
        return CredentialDigest.of(raw);
    }

    static String newGuard(long version) {
        return "active:" + version + ":" + UUID.randomUUID();
    }

    static String guardKey(String owner) {
        return "admin:guard:{" + owner + "}";
    }

    static String lookup(String digest) {
        return "admin:session-lookup:" + digest;
    }

    private static String[] sessionKeys(String owner, String digest) {
        if (!owner.matches("[0-9]+")) {
            throw AdminErrors.unavailable();
        }
        return new String[] {guardKey(owner), "admin:session:{" + owner + "}:" + digest};
    }

    private static String receiptKey(long id, String operation) {
        return "admin:auth-receipt:{" + id + "}:" + operation;
    }

    private static String[] mutationKeys(long id, String operation) {
        return new String[] {guardKey(Long.toString(id)), receiptKey(id, operation)};
    }

    public record Session(
            String owner,
            String digest,
            String guard,
            String username,
            AdminRole role,
            boolean mustChangePassword,
            long expiresAt) {
        AdminView view() {
            return new AdminView(owner, username, role.value(), "enabled", mustChangePassword);
        }
    }

    public record Issued(String credential, Session session) {
        @Override
        public String toString() {
            return "Issued[credential=redacted]";
        }
    }
}
