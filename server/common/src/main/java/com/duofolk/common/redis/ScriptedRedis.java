package com.duofolk.common.redis;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Redis access shared by the services. Lua scripts are parsed once and executed by their SHA, so callers keep
 * the script source next to the code that uses it. {@link #execute} reports any Redis failure as the error the
 * service chose for "temporarily unavailable".
 */
public class ScriptedRedis {
    private static final Supplier<ApiException> DEFAULT_UNAVAILABLE =
            () -> new ApiException(ErrorCode.UNAVAILABLE, "Service is temporarily unavailable");

    private final StringRedisTemplate redis;
    private final Supplier<? extends RuntimeException> unavailable;
    private final Map<String, RedisScript<?>> scripts = new ConcurrentHashMap<>();

    public ScriptedRedis(StringRedisTemplate redis) {
        this(redis, DEFAULT_UNAVAILABLE);
    }

    public ScriptedRedis(StringRedisTemplate redis, Supplier<? extends RuntimeException> unavailable) {
        this.redis = Objects.requireNonNull(redis);
        this.unavailable = Objects.requireNonNull(unavailable);
    }

    public StringRedisTemplate template() {
        return redis;
    }

    /** Runs Redis operations; a Redis failure is thrown as the configured unavailable error. */
    public <T> T execute(Function<ScriptedRedis, T> action) {
        try {
            return action.apply(this);
        } catch (DataAccessException failure) {
            throw unavailable.get();
        }
    }

    public Long evalLong(String script, List<String> keys, String... args) {
        return redis.execute(script(script, Long.class), keys, (Object[]) args);
    }

    public String evalString(String script, List<String> keys, String... args) {
        return redis.execute(script(script, String.class), keys, (Object[]) args);
    }

    /** A script returning a Lua table; elements must be strings. A missing reply is an empty list. */
    public List<String> evalList(String script, List<String> keys, String... args) {
        List<?> result = redis.execute(script(script, List.class), keys, (Object[]) args);
        return result == null
                ? List.of()
                : result.stream().map(String.class::cast).toList();
    }

    @SuppressWarnings("unchecked")
    private <T> RedisScript<T> script(String source, Class<T> type) {
        return (RedisScript<T>)
                scripts.computeIfAbsent(type.getName() + ":" + source, ignored -> RedisScript.of(source, type));
    }
}
