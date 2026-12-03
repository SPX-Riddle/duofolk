package com.duofolk.user.auth;

import com.duofolk.common.redis.ScriptedRedis;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

@Component
public class RedisEmailCodeStore implements EmailCodeService.EmailCodeStore {
    private final ScriptedRedis redis;

    public RedisEmailCodeStore(ScriptedRedis redis) {
        this.redis = redis;
    }

    static String[] keys(String email, String purpose) {
        String slot = RedisSessionStore.digest(email);
        return new String[] {"user:email-code:{" + slot + "}:" + purpose, "user:email-cooldown:{" + slot + "}"};
    }

    @Override
    public void put(EmailCodeService.Entry entry) {
        long retry = redis.execute(c -> c.evalLong(
                """
            local retry = redis.call('PTTL', KEYS[2])
            if retry > 0 then return retry end
            redis.call('HSET', KEYS[1], 'digest', ARGV[1], 'attempts', '0', 'expires', ARGV[2])
            redis.call('PEXPIREAT', KEYS[1], ARGV[2])
            redis.call('SET', KEYS[2], ARGV[1], 'PX', 60000)
            return 0
            """,
                List.of(keys(entry.email(), entry.purpose())),
                HexFormat.of().formatHex(entry.digest()),
                Long.toString(entry.expiresAt().toEpochMilli())));
        if (retry > 0) {
            throw AuthRateLimits.limited((retry + 999) / 1000);
        }
    }

    @Override
    public Optional<EmailCodeService.Entry> get(String email, String purpose) {
        var fields =
                redis.execute(c -> c.template().<String, String>opsForHash().entries(keys(email, purpose)[0]));
        if (fields.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new EmailCodeService.Entry(
                email,
                purpose,
                HexFormat.of().parseHex(fields.get("digest")),
                Integer.parseInt(fields.get("attempts")),
                Instant.ofEpochMilli(Long.parseLong(fields.get("expires")))));
    }

    @Override
    public void delete(String email, String purpose) {
        redis.execute(c -> c.template().delete(keys(email, purpose)[0]));
    }

    @Override
    public boolean consume(String email, String purpose, byte[] digest, Instant now) {
        return Long.valueOf(1)
                .equals(redis.execute(c -> c.evalLong(
                        """
            local expires = redis.call('HGET', KEYS[1], 'expires')
            if not expires or tonumber(expires) <= tonumber(ARGV[2]) then return 0 end
            if redis.call('HGET', KEYS[1], 'digest') == ARGV[1] then
              redis.call('DEL', KEYS[1]); return 1
            end
            if redis.call('HINCRBY', KEYS[1], 'attempts', 1) >= 5 then redis.call('DEL', KEYS[1]) end
            return 0
            """,
                        List.of(keys(email, purpose)),
                        HexFormat.of().formatHex(digest),
                        Long.toString(now.toEpochMilli()))));
    }

    @Override
    public void cancel(String email, String purpose, byte[] digest) {
        redis.execute(c ->
                c.evalLong("""
            if redis.call('HGET', KEYS[1], 'digest') == ARGV[1] then redis.call('DEL', KEYS[1]) end
            if redis.call('GET', KEYS[2]) == ARGV[1] then redis.call('DEL', KEYS[2]) end
            return 1
            """, List.of(keys(email, purpose)), HexFormat.of().formatHex(digest)));
    }
}
