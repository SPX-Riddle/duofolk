package com.duofolk.chat.delivery;

import com.duofolk.common.redis.RedisCalls;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class RedisRuntimeStore implements AgentRuntimes.Store {
    private final StringRedisTemplate redis;
    private final JsonMapper json;

    public RedisRuntimeStore(StringRedisTemplate redis, JsonMapper json) {
        this.redis = redis;
        this.json = json;
    }

    public void put(long agent, Map<String, Object> status) {
        redis.opsForValue().set(key(agent), json.writeValueAsString(status));
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> get(long agent) {
        String value = redis.opsForValue().get(key(agent));
        return value == null ? null : json.readValue(value, Map.class);
    }

    /** One GET per Agent, sent back to back: one round trip. */
    @SuppressWarnings("unchecked")
    public Map<Long, Map<String, Object>> getAll(Collection<Long> agents) {
        var ordered = List.copyOf(agents);
        var values = RedisCalls.concurrently(redis, ordered, (c, agent) -> c.get(RedisCalls.bytes(key(agent))));
        var result = new HashMap<Long, Map<String, Object>>();
        for (int i = 0; i < ordered.size(); i++) {
            String value = RedisCalls.text(values.get(i));
            if (value != null) {
                result.put(ordered.get(i), json.readValue(value, Map.class));
            }
        }
        return result;
    }

    private static String key(long agent) {
        return "chat:runtime:{" + agent + "}";
    }
}
