package com.duofolk.chat.connection;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.redis.AccountRecord;
import com.duofolk.common.redis.RedisCalls;
import io.lettuce.core.LettuceFutures;
import io.lettuce.core.RedisClient;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.SetArgs;
import io.lettuce.core.cluster.RedisClusterClient;
import io.lettuce.core.cluster.api.async.RedisClusterAsyncCommands;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Routes are {@code r:<connection>} fields of each user's {@link AccountRecord}; a connection evicted by
 * the per-user limit leaves an expiring {@code x:<connection>} field so it cannot register again.
 *
 * <p>A replica is live while its key {@code chat:instance:<replica>} exists; it renews the key every few seconds.
 * Each replica also lists its routes as {@code <user>:<connection>} in the set {@code chat:instance:<replica>:routes},
 * written in the same round trip as the route itself, and keeps a plan in the presence plans that comes due when its
 * key would expire. So when a replica stops without closing its connections, the presence scan that claims its plan
 * finds the users it left without a route (see {@link #stranded}).
 */
public final class RedisConnectionRoutes implements ConnectionRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(RedisConnectionRoutes.class);
    static final Duration INSTANCE_TTL = Duration.ofSeconds(30);
    /** Outlives a stopped replica until its users are planned, many renewals over, should that never happen. */
    static final Duration ROUTE_LIST_TTL = Duration.ofMinutes(5);

    private static final Duration PUBLISH_TIMEOUT = Duration.ofSeconds(1);
    private static final String ROUTE = AccountRecord.ROUTE;
    private final StringRedisTemplate redis;
    /** Spring Data Redis has no sharded pub/sub API, so subscriptions use the shared Lettuce client directly. */
    private final StatefulRedisPubSubConnection<String, String> subscription;
    /** How long a replica's liveness is trusted before Redis is asked again. */
    private final Duration liveness;

    private final Map<String, Long> checkedUntil = new ConcurrentHashMap<>();
    private final Map<String, Boolean> alive = new ConcurrentHashMap<>();

    private final JsonMapper json = JacksonDefaults.mapper();
    private String replica;

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> REGISTER = RedisScript.of("""
        if redis.call('HEXISTS',KEYS[1],'x:'..ARGV[1]) == 1 then return {'replaced'} end
        redis.call('HSET',KEYS[1],'r:'..ARGV[1],ARGV[2])
        local all=redis.call('HGETALL',KEYS[1]);local web={}
        for i=1,#all,2 do if string.sub(all[i],1,2)=='r:' then
          local r=cjson.decode(all[i+1]);if r.channel=='web' then table.insert(web,r) end end end
        table.sort(web,function(a,b) if a.openedAt==b.openedAt then return a.connection<b.connection end
        return a.openedAt<b.openedAt end)
        local removed={}
        while #web>10 do local old=table.remove(web,1);redis.call('HDEL',KEYS[1],'r:'..old.connection)
          redis.call('HSET',KEYS[1],'x:'..old.connection,'1')
          redis.call('HEXPIRE',KEYS[1],86400,'FIELDS',1,'x:'..old.connection)
          table.insert(removed,cjson.encode(old)) end
        return removed
        """, List.class);

    public RedisConnectionRoutes(StringRedisTemplate redis, LettuceConnectionFactory factory) {
        this(redis, factory, Duration.ofSeconds(5));
    }

    public RedisConnectionRoutes(StringRedisTemplate redis, LettuceConnectionFactory factory, Duration liveness) {
        this.redis = redis;
        this.liveness = liveness;
        subscription = switch (factory.getRequiredNativeClient()) {
            case RedisClient client -> client.connectPubSub();
            case RedisClusterClient cluster -> cluster.connectPubSub();
            default -> throw new IllegalStateException("Unsupported Redis client");
        };
    }

    public void start(String replica, Consumer<String> receive) {
        this.replica = replica;
        subscription.addListener(new RedisPubSubAdapter<>() {
            @Override
            public void message(String channel, String message) {
                receive.accept(message);
            }

            @Override
            public void smessage(String channel, String message) {
                receive.accept(message);
            }
        });
        subscription.sync().ssubscribe("chat:inst:" + replica);
        renew(replica);
    }

    public List<Route> register(ConnectionContext connection) {
        long user = Long.parseLong(connection.authorization().subjectId());
        routes(user);
        var route = new Route(
                connection.id(),
                connection.replica(),
                connection.openedAt().toEpochMilli(),
                connection.authorization().channel());
        String body = json.writeValueAsString(route);
        // The route and its entry in the replica's list are in different slots: two commands, one round trip.
        var results = RedisCalls.concurrently(
                redis,
                List.of(true, false),
                (c, script) -> script
                        ? c.eval(
                                REGISTER.getScriptAsString(),
                                ScriptOutputType.MULTI,
                                new byte[][] {RedisCalls.bytes(key(user))},
                                RedisCalls.bytes(connection.id()),
                                RedisCalls.bytes(body))
                        : c.sadd(
                                RedisCalls.bytes(routeList(connection.replica())),
                                RedisCalls.bytes(listed(user, connection.id()))));
        var removed =
                ((List<?>) results.getFirst()).stream().map(RedisCalls::text).toList();
        if (removed.contains("replaced")) {
            throw new ReplacedConnection();
        }
        return removed.stream().map(v -> json.readValue(v, Route.class)).toList();
    }

    public void remove(ConnectionContext connection) {
        long user = Long.parseLong(connection.authorization().subjectId());
        RedisCalls.concurrently(
                redis,
                List.of(true, false),
                (c, route) -> route
                        ? c.hdel(RedisCalls.bytes(key(user)), RedisCalls.bytes(ROUTE + connection.id()))
                        : c.srem(
                                RedisCalls.bytes(routeList(connection.replica())),
                                RedisCalls.bytes(listed(user, connection.id()))));
    }

    @Override
    public List<Route> routes(long user) {
        return routes(List.of(user)).getOrDefault(user, List.of());
    }

    /** One pipelined read for all users; routes on replicas that stopped renewing are removed in one more. */
    @Override
    public Map<Long, List<Route>> routes(Collection<Long> users) {
        var ordered = List.copyOf(new LinkedHashSet<>(users));
        var records = RedisCalls.concurrently(redis, ordered, (c, user) -> c.hgetall(RedisCalls.bytes(key(user))));
        var found = new LinkedHashMap<Long, List<Route>>();
        for (int i = 0; i < ordered.size(); i++) {
            var list = new ArrayList<Route>();
            for (var field : ((Map<?, ?>) records.get(i)).entrySet()) {
                if (text(field.getKey()).startsWith(ROUTE)) {
                    list.add(json.readValue(text(field.getValue()), Route.class));
                }
            }
            found.put(ordered.get(i), list);
        }
        var live = live(found.values().stream()
                .flatMap(List::stream)
                .map(Route::replica)
                .collect(Collectors.toSet()));
        var result = new LinkedHashMap<Long, List<Route>>();
        var stale = new ArrayList<Map.Entry<Long, String>>();
        found.forEach((user, list) -> {
            for (var route : list) {
                if (!live.contains(route.replica())) {
                    stale.add(Map.entry(user, route.connection()));
                }
            }
            result.put(
                    user, list.stream().filter(r -> live.contains(r.replica())).toList());
        });
        RedisCalls.concurrently(
                redis,
                stale,
                (c, route) ->
                        c.hdel(RedisCalls.bytes(key(route.getKey())), RedisCalls.bytes(ROUTE + route.getValue())));
        return result;
    }

    /**
     * Liveness is judged as {@link #routes} judges it, so a replica whose renewal is only late keeps its users: one
     * read of the stopped replicas' route lists, one of their users' routes, and one removal of the stale ones.
     */
    @Override
    public Map<String, Set<Long>> stranded(Collection<String> replicas) {
        var stopped = new ArrayList<>(new LinkedHashSet<>(replicas));
        stopped.removeAll(live(new HashSet<>(stopped)));
        if (stopped.isEmpty()) {
            return Map.of();
        }
        var lists = RedisCalls.concurrently(redis, stopped, (c, r) -> c.smembers(RedisCalls.bytes(routeList(r))));
        var listed = new LinkedHashMap<String, Set<Long>>();
        var users = new LinkedHashSet<Long>();
        for (int i = 0; i < stopped.size(); i++) {
            var those = new LinkedHashSet<Long>();
            for (var entry : (Collection<?>) lists.get(i)) {
                String text = RedisCalls.text(entry);
                those.add(Long.parseLong(text.substring(0, text.indexOf(':'))));
            }
            listed.put(stopped.get(i), those);
            users.addAll(those);
        }
        var current = routes(users);
        var result = new LinkedHashMap<String, Set<Long>>();
        listed.forEach((replica, those) -> result.put(
                replica,
                those.stream()
                        .filter(user -> current.get(user).isEmpty())
                        .collect(Collectors.toCollection(LinkedHashSet::new))));
        return result;
    }

    @Override
    public void forget(Collection<String> replicas) {
        RedisCalls.concurrently(
                redis, List.copyOf(replicas), (c, replica) -> c.del(RedisCalls.bytes(routeList(replica))));
    }

    @Override
    public Set<String> live(Set<String> replicas) {
        long now = System.nanoTime();
        var stale = replicas.stream()
                .filter(r -> !r.equals(replica) && checkedUntil.getOrDefault(r, now) <= now)
                .toList();
        if (!stale.isEmpty()) {
            var exists = RedisCalls.concurrently(redis, stale, (c, r) -> c.exists(RedisCalls.bytes(instance(r))));
            for (int i = 0; i < stale.size(); i++) {
                alive.put(stale.get(i), Long.valueOf(1).equals(exists.get(i)));
                checkedUntil.put(stale.get(i), now + liveness.toNanos());
            }
        }
        return replicas.stream()
                .filter(r -> r.equals(replica) || Boolean.TRUE.equals(alive.get(r)))
                .collect(Collectors.toSet());
    }

    private static String text(Object value) {
        return RedisCalls.text(value);
    }

    public void publish(String replica, String message) {
        redis.execute((RedisCallback<Long>) connection -> spublish(connection, "chat:inst:" + replica, message));
    }

    /** The liveness key, the replica's plan due when that key would expire, and the route list's expiry, at once. */
    public void renew(String replica) {
        long expires = System.currentTimeMillis() + INSTANCE_TTL.toMillis();
        RedisCalls.concurrently(redis, List.of(0, 1, 2), (c, step) -> switch (step) {
            case 0 ->
                c.set(RedisCalls.bytes(instance(replica)), RedisCalls.bytes("live"), SetArgs.Builder.ex(INSTANCE_TTL));
            case 1 ->
                c.zadd(
                        RedisCalls.bytes(PresenceService.OFFLINE_PLANS),
                        (double) expires,
                        RedisCalls.bytes(PresenceService.replicaPlan(replica)));
            default -> c.expire(RedisCalls.bytes(routeList(replica)), ROUTE_LIST_TTL);
        });
    }

    /** The connections were closed and cleaned up before this, so nothing is left for the replica's plan. */
    public void close() {
        if (replica != null) {
            try {
                RedisCalls.concurrently(redis, List.of(0, 1, 2), (c, step) -> switch (step) {
                    case 0 -> c.del(RedisCalls.bytes(instance(replica)));
                    case 1 -> c.del(RedisCalls.bytes(routeList(replica)));
                    default ->
                        c.zrem(
                                RedisCalls.bytes(PresenceService.OFFLINE_PLANS),
                                RedisCalls.bytes(PresenceService.replicaPlan(replica)));
                });
            } catch (RuntimeException unavailable) {
                // The keys expire on their own when Redis is unreachable during shutdown, and the plan finds no users.
                LOG.warn("Replica keys not removed at shutdown", unavailable);
            }
        }
        subscription.close();
    }

    private static Long spublish(RedisConnection connection, String channel, String message) {
        @SuppressWarnings("unchecked")
        var commands = (RedisClusterAsyncCommands<byte[], byte[]>) connection.getNativeConnection();
        return LettuceFutures.awaitOrCancel(
                commands.spublish(channel.getBytes(StandardCharsets.UTF_8), message.getBytes(StandardCharsets.UTF_8)),
                PUBLISH_TIMEOUT.toMillis(),
                TimeUnit.MILLISECONDS);
    }

    private static String key(long user) {
        return AccountRecord.key(Long.toString(user));
    }

    static String instance(String replica) {
        return "chat:instance:" + replica;
    }

    static String routeList(String replica) {
        return "chat:instance:" + replica + ":routes";
    }

    private static String listed(long user, String connection) {
        return user + ":" + connection;
    }

    public static final class ReplacedConnection extends RuntimeException {}
}
