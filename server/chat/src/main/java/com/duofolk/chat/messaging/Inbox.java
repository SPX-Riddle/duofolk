package com.duofolk.chat.messaging;

import com.duofolk.chat.connection.ConnectionPush;
import com.duofolk.chat.connection.ConnectionRoutes;
import com.duofolk.chat.user.model.ConnectionChannel;
import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.AccountRecord;
import com.duofolk.common.redis.RedisCalls;
import io.lettuce.core.ScriptOutputType;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Each human user's change stream: {@code inboxSeq} in their record numbers the events, and
 * {@code user:{id}:inbox} keeps the last {@link #KEPT} of them as references. Appending numbers the
 * event, stores it and returns the user's routes in one script, so a batch for many users costs one round
 * trip before the push. The stream is a cache: a client that cannot catch up from it reloads.
 */
@Component
public class Inbox {
    public static final int KEPT = 1000;
    /** The field of the user's record that numbers their events. */
    public static final String SEQUENCE = "inboxSeq";

    private static final long IDLE_SECONDS = 7 * 86400;
    private static final byte[] APPEND = RedisCalls.bytes("""
        local n = redis.call('HINCRBY', KEYS[1], 'inboxSeq', 1)
        -- A counter that went back (its record was lost or rewritten) cannot extend an older stream, and XADD
        -- would reject every later number up to the old top.
        local top = redis.call('XREVRANGE', KEYS[2], '+', '-', 'COUNT', 1)
        if #top > 0 and tonumber(string.match(top[1][1], '-(%d+)$')) >= n then redis.call('DEL', KEYS[2]) end
        redis.call('XADD', KEYS[2], 'MAXLEN', '~', ARGV[2], '0-' .. n, 'e', ARGV[1])
        redis.call('EXPIRE', KEYS[2], ARGV[3])
        local result = {n}
        local fields = redis.call('HGETALL', KEYS[1])
        for i = 1, #fields, 2 do
          if string.sub(fields[i], 1, 2) == 'r:' then table.insert(result, fields[i + 1]) end
        end
        return result
        """);
    private static final byte[] READ = RedisCalls.bytes("""
        local current = tonumber(redis.call('HGET', KEYS[1], 'inboxSeq') or '0')
        local first = redis.call('XRANGE', KEYS[2], '-', '+', 'COUNT', 1)
        local oldest = 0
        if #first > 0 then oldest = tonumber(string.match(first[1][1], '-(%d+)$')) end
        local result = {current, oldest}
        if tonumber(ARGV[1]) < current then
          for _, entry in ipairs(redis.call('XRANGE', KEYS[2], '0-' .. (ARGV[1] + 1), '+', 'COUNT', ARGV[2])) do
            table.insert(result, entry[2][2])
          end
        end
        return result
        """);

    /** One event for one user: the stored references and, for the push only, the content they refer to. */
    public record Event(long user, Map<String, Object> stored, Map<String, Object> content) {}

    /** What a client asked to catch up on: the events after its number, or a reset. */
    public record Page(long inboxSeq, List<Map<String, Object>> events, boolean hasMore, boolean resetRequired) {}

    private final StringRedisTemplate redis;
    private final ConnectionPush push;
    private final JsonMapper json = JacksonDefaults.mapper();

    /** The push is lazy: the connections it pushes through deliver frames to services that append here. */
    public Inbox(StringRedisTemplate redis, @Lazy ConnectionPush push) {
        this.redis = redis;
        this.push = push;
    }

    /** Numbers, stores and pushes the events; a user may receive several, in list order. */
    public void append(List<Event> events) {
        append(events, List.of());
    }

    /**
     * Appends and pushes like {@link #append(List)} and reads the records of {@code records} in the same round
     * trip, as field-to-value maps; a user without a record maps to an empty one.
     */
    public Map<Long, Map<String, String>> append(List<Event> events, Collection<Long> records) {
        var items = new ArrayList<Object>(events);
        items.addAll(new LinkedHashSet<>(records));
        var results = RedisCalls.concurrently(redis, items, (commands, item) -> {
            if (!(item instanceof Event event)) {
                return commands.hgetall(RedisCalls.bytes(AccountRecord.key(item.toString())));
            }
            String user = Long.toString(event.user());
            return commands.eval(
                    APPEND,
                    ScriptOutputType.MULTI,
                    new byte[][] {RedisCalls.bytes(AccountRecord.key(user)), RedisCalls.bytes(AccountRecord.inbox(user))
                    },
                    RedisCalls.bytes(json.writeValueAsString(event.stored())),
                    RedisCalls.bytes(Integer.toString(KEPT)),
                    RedisCalls.bytes(Long.toString(IDLE_SECONDS)));
        });
        var deliveries = new ArrayList<ConnectionPush.Delivery>();
        for (int i = 0; i < events.size(); i++) {
            var reply = (List<?>) results.get(i);
            var routes = new ArrayList<ConnectionRoutes.Route>();
            for (var route : reply.subList(1, reply.size())) {
                var value = json.readValue(RedisCalls.text(route), ConnectionRoutes.Route.class);
                if (value.channel() == ConnectionChannel.WEB) {
                    routes.add(value);
                }
            }
            var event = events.get(i);
            var data = new LinkedHashMap<String, Object>();
            data.put("inboxSeq", Long.toString((Long) reply.getFirst()));
            data.putAll(event.stored());
            data.putAll(event.content());
            deliveries.add(
                    new ConnectionPush.Delivery(event.user(), routes, Map.of("type", "inboxEvent", "data", data)));
        }
        var read = new LinkedHashMap<Long, Map<String, String>>();
        for (int i = events.size(); i < items.size(); i++) {
            var fields = new LinkedHashMap<String, String>();
            ((Map<?, ?>) results.get(i))
                    .forEach((field, value) -> fields.put(RedisCalls.text(field), RedisCalls.text(value)));
            read.put((Long) items.get(i), fields);
        }
        push.deliver(deliveries);
        return read;
    }

    /** The serialized size of an event, for frame budgets. */
    public int size(Map<String, Object> event) {
        return json.writeValueAsBytes(event).length;
    }

    public long current(long user) {
        Object value = redis.opsForHash().get(AccountRecord.key(Long.toString(user)), SEQUENCE);
        return value == null ? 0 : Long.parseLong(value.toString());
    }

    /** The stored events after {@code after}, each with its {@code inboxSeq}; content is the caller's to add. */
    public Page read(long user, long after, int limit) {
        String id = Long.toString(user);
        var reply = (List<?>) RedisCalls.concurrently(
                        redis,
                        List.of(id),
                        (commands, ignored) -> commands.eval(
                                READ,
                                ScriptOutputType.MULTI,
                                new byte[][] {
                                    RedisCalls.bytes(AccountRecord.key(id)), RedisCalls.bytes(AccountRecord.inbox(id))
                                },
                                RedisCalls.bytes(Long.toString(after)),
                                RedisCalls.bytes(Integer.toString(limit))))
                .getFirst();
        long current = (Long) reply.get(0);
        long oldest = (Long) reply.get(1);
        boolean kept = after == current || oldest > 0 && oldest <= after + 1;
        if (after > current || current - after > KEPT || !kept) {
            return new Page(current, List.of(), false, true);
        }
        var events = new ArrayList<Map<String, Object>>();
        long seq = after;
        for (var stored : reply.subList(2, reply.size())) {
            @SuppressWarnings("unchecked")
            Map<String, Object> event = new LinkedHashMap<>(json.readValue(RedisCalls.text(stored), Map.class));
            seq++;
            var numbered = new LinkedHashMap<String, Object>();
            numbered.put("inboxSeq", Long.toString(seq));
            numbered.putAll(event);
            events.add(numbered);
        }
        return new Page(current, events, seq < current, false);
    }
}
