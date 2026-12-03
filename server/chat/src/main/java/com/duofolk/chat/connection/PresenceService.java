package com.duofolk.chat.connection;

import com.duofolk.chat.messaging.ChatAccounts;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.common.redis.AccountRecord;
import com.duofolk.common.redis.RedisCalls;
import io.lettuce.core.ScriptOutputType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;

/**
 * A user is online while any of their connections has a route; banned and deactivated accounts lose
 * their connections, so the account status is not consulted. Friends learn of a change once: the state
 * already announced is kept in the user's record and changed by compare and set, on whichever replica.
 * Going offline is announced after a grace period: the plan is a member of one sorted set in Valkey scored by
 * its due time, which any replica's scan claims and carries out, and which a reconnection removes.
 *
 * <p>A replica that stops without closing its connections plans nothing for their users. Each replica therefore
 * keeps a plan of its own in the set, {@code r:<replica>}, which every renewal moves to when its liveness key would
 * expire. The scan that claims it after it came due asks the routes whether the replica is still live, judged as
 * routes are, and plans the users it left without a route at once, the grace counting from then.
 */
@Service
public class PresenceService {
    private static final Logger LOG = LoggerFactory.getLogger(PresenceService.class);
    static final String OFFLINE_PLANS = "chat:presence:offline";
    static final long GRACE_MILLIS = 30_000;
    /** A claimed plan comes due again after this long, so a replica that stopped meanwhile leaves no plan behind. */
    static final long CLAIM_MILLIS = 60_000;

    static final int CLAIM_LIMIT = 100;
    /** A replica found live although its plan came due is looked at again after this long. */
    static final long RECHECK_MILLIS = 10_000;

    private static final String REPLICA_PLAN = "r:";

    private static final RedisScript<Long> ANNOUNCE = RedisScript.of("""
        if ARGV[1] == 'offline' then
          for _, field in ipairs(redis.call('HKEYS', KEYS[1])) do
            if string.sub(field, 1, 2) == 'r:' then return 0 end
          end
        end
        if redis.call('HGET', KEYS[1], 'presence') == ARGV[1] then return 0 end
        redis.call('HSET', KEYS[1], 'presence', ARGV[1])
        return 1
        """, Long.class);

    /** Takes the due plans, up to ARGV[3], and makes them due again at ARGV[2] in case this replica stops. */
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> CLAIM = RedisScript.of("""
        local due = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', ARGV[1], 'LIMIT', 0, tonumber(ARGV[3]))
        for _, user in ipairs(due) do redis.call('ZADD', KEYS[1], 'XX', ARGV[2], user) end
        return due
        """, List.class);

    /**
     * Ends the plans still claimed at ARGV[1]: removed when ARGV[2] is empty, otherwise due again then. A plan
     * cancelled or planned anew meanwhile has another score and is left alone.
     */
    private static final RedisScript<Long> SETTLE = RedisScript.of("""
        for i = 3, #ARGV do
          local score = redis.call('ZSCORE', KEYS[1], ARGV[i])
          if score and tonumber(score) == tonumber(ARGV[1]) then
            if ARGV[2] == '' then redis.call('ZREM', KEYS[1], ARGV[i])
            else redis.call('ZADD', KEYS[1], 'XX', ARGV[2], ARGV[i]) end
          end
        end
        return 0
        """, Long.class);

    /** Records the announced state; true when it changed and friends must be told. */
    interface Announcements {
        boolean change(long user, boolean online);

        /** The users among these whose announced state became offline. */
        default Set<Long> offline(Collection<Long> users) {
            var changed = new HashSet<Long>();
            for (long user : users) {
                if (change(user, false)) {
                    changed.add(user);
                }
            }
            return changed;
        }
    }

    /**
     * The offline announcements planned for later, by user, with their due time; a member is a user ID or a
     * replica's plan ({@link #replicaPlan}).
     */
    interface Plans {
        /** Plans the announcements unless one is planned already: the grace counts from the first disconnection. */
        void plan(Collection<Long> users, long due);

        void cancel(long user);

        /** The plans due by {@code now}, which become due again at {@code until} unless settled first. */
        List<String> claim(long now, long until, int limit);

        /** Removes the plans still claimed until {@code claimed}, or makes them due at {@code due}. */
        void settle(Collection<String> members, long claimed, Long due);
    }

    /** The plan a replica keeps for the users it would strand by stopping. */
    static String replicaPlan(String replica) {
        return REPLICA_PLAN + replica;
    }

    private final ConnectionPush push;
    private final ChatAccounts accounts;
    private final Clock clock;
    private final Announcements announcements;
    private final Plans plans;

    @Autowired
    public PresenceService(ConnectionPush push, ChatAccounts accounts, StringRedisTemplate redis) {
        this(push, accounts, Clock.systemUTC(), redis);
    }

    PresenceService(ConnectionPush push, ChatAccounts accounts, Clock clock, StringRedisTemplate redis) {
        this(push, accounts, clock, shared(redis), plans(redis));
    }

    /** Keeps the announced state and the plans in this process, for a single replica. */
    public PresenceService(ConnectionPush push, ChatAccounts accounts) {
        this(push, accounts, Clock.systemUTC());
    }

    public PresenceService(ConnectionPush push, ChatAccounts accounts, Clock clock) {
        this(push, accounts, clock, local(), localPlans());
    }

    PresenceService(ConnectionPush push, ChatAccounts accounts, Clock clock, Announcements announcements, Plans plans) {
        this.push = push;
        this.accounts = accounts;
        this.clock = clock;
        this.announcements = announcements;
        this.plans = plans;
    }

    static Announcements shared(StringRedisTemplate redis) {
        return new Announcements() {
            @Override
            public boolean change(long user, boolean online) {
                return Long.valueOf(1)
                        .equals(redis.execute(ANNOUNCE, List.of(key(user)), online ? "online" : "offline"));
            }

            /** One round trip for all of them. */
            @Override
            public Set<Long> offline(Collection<Long> users) {
                var ordered = List.copyOf(users);
                var results = RedisCalls.concurrently(
                        redis,
                        ordered,
                        (commands, user) -> commands.eval(
                                ANNOUNCE.getScriptAsString(),
                                ScriptOutputType.INTEGER,
                                new byte[][] {RedisCalls.bytes(key(user))},
                                RedisCalls.bytes("offline")));
                var changed = new HashSet<Long>();
                for (int i = 0; i < ordered.size(); i++) {
                    if (Long.valueOf(1).equals(results.get(i))) {
                        changed.add(ordered.get(i));
                    }
                }
                return changed;
            }
        };
    }

    static Plans plans(StringRedisTemplate redis) {
        return new Plans() {
            @Override
            public void plan(Collection<Long> users, long due) {
                if (!users.isEmpty()) {
                    redis.opsForZSet()
                            .addIfAbsent(
                                    OFFLINE_PLANS,
                                    users.stream()
                                            .map(user ->
                                                    ZSetOperations.TypedTuple.of(Long.toString(user), (double) due))
                                            .collect(Collectors.toSet()));
                }
            }

            @Override
            public void cancel(long user) {
                redis.opsForZSet().remove(OFFLINE_PLANS, Long.toString(user));
            }

            @Override
            public List<String> claim(long now, long until, int limit) {
                List<?> due = redis.execute(
                        CLAIM,
                        List.of(OFFLINE_PLANS),
                        Long.toString(now),
                        Long.toString(until),
                        Integer.toString(limit));
                return due == null
                        ? List.of()
                        : due.stream().map(member -> (String) member).toList();
            }

            @Override
            public void settle(Collection<String> members, long claimed, Long due) {
                if (members.isEmpty()) {
                    return;
                }
                var args = new ArrayList<String>();
                args.add(Long.toString(claimed));
                args.add(due == null ? "" : Long.toString(due));
                args.addAll(members);
                redis.execute(SETTLE, List.of(OFFLINE_PLANS), args.toArray());
            }
        };
    }

    private static Announcements local() {
        var states = new ConcurrentHashMap<Long, Boolean>();
        return (user, online) -> !Objects.equals(states.put(user, online), online);
    }

    private static Plans localPlans() {
        var due = new ConcurrentHashMap<String, Long>();
        return new Plans() {
            @Override
            public void plan(Collection<Long> users, long at) {
                users.forEach(user -> due.putIfAbsent(Long.toString(user), at));
            }

            @Override
            public void cancel(long user) {
                due.remove(Long.toString(user));
            }

            @Override
            public synchronized List<String> claim(long now, long until, int limit) {
                var claimed = due.entrySet().stream()
                        .filter(plan -> plan.getValue() <= now)
                        .map(Map.Entry::getKey)
                        .limit(limit)
                        .toList();
                claimed.forEach(user -> due.put(user, until));
                return claimed;
            }

            @Override
            public synchronized void settle(Collection<String> members, long claimed, Long at) {
                for (var user : members) {
                    if (at == null) {
                        due.remove(user, claimed);
                    } else {
                        due.replace(user, claimed, at);
                    }
                }
            }
        };
    }

    private static String key(long user) {
        return AccountRecord.key(Long.toString(user));
    }

    /** The caller was authenticated by this request; one route read answers every user. */
    public Map<String, Object> query(ChatActor actor, List<String> users) {
        if (users == null || users.size() > 500) {
            throw fail("INVALID_ARGUMENT");
        }
        var online = push.online(users.stream().map(value -> id(value)).toList());
        return map(
                "items",
                users.stream()
                        .map(value -> map("userId", value, "online", online.contains(id(value))))
                        .toList());
    }

    public boolean online(long user) {
        return push.online(user);
    }

    public void changed(long user) {
        if (online(user)) {
            plans.cancel(user);
            if (announcements.change(user, true)) {
                notifyFriends(List.of(user), true);
            }
        } else {
            plans.plan(List.of(user), clock.millis() + GRACE_MILLIS);
        }
    }

    /**
     * Claims the due offline plans of every replica. A plan is carried out once: the claim moves its due time
     * ahead, so another replica's scan skips it, and the compare and set of the announced state tells friends once
     * even if a claim lapses. A failure before the announcement makes the plans due again at once. A claimed
     * replica plan that finds the replica stopped plans its stranded users; planning keeps an existing plan, so
     * doing it twice plans nothing more.
     */
    public void scan() {
        long now = clock.millis();
        long until = now + CLAIM_MILLIS;
        var claimed = plans.claim(now, until, CLAIM_LIMIT);
        if (claimed.isEmpty()) {
            return;
        }
        var users = new ArrayList<Long>();
        var replicas = new ArrayList<String>();
        for (var member : claimed) {
            if (member.startsWith(REPLICA_PLAN)) {
                replicas.add(member.substring(REPLICA_PLAN.length()));
            } else {
                users.add(Long.parseLong(member));
            }
        }
        Map<String, Set<Long>> stopped;
        Set<Long> changed;
        try {
            stopped = replicas.isEmpty() ? Map.of() : push.stranded(replicas);
            if (!stopped.isEmpty()) {
                plans.plan(
                        stopped.values().stream()
                                .flatMap(Set::stream)
                                .collect(Collectors.toCollection(LinkedHashSet::new)),
                        now + GRACE_MILLIS);
                push.forget(stopped.keySet());
            }
            if (users.isEmpty()) {
                changed = Set.of();
            } else {
                var online = push.online(users);
                changed = announcements.offline(
                        users.stream().filter(user -> !online.contains(user)).toList());
            }
        } catch (RuntimeException unavailable) {
            LOG.warn("Offline notifications of {} plans will be retried", claimed.size(), unavailable);
            plans.settle(claimed, until, now);
            return;
        }
        try {
            notifyFriends(changed, false);
        } catch (RuntimeException unavailable) {
            LOG.warn("Offline notifications of {} users did not reach their friends", changed.size(), unavailable);
        }
        var live = replicas.stream()
                .filter(replica -> !stopped.containsKey(replica))
                .map(PresenceService::replicaPlan)
                .toList();
        var done = new ArrayList<String>();
        users.forEach(user -> done.add(Long.toString(user)));
        stopped.keySet().forEach(replica -> done.add(replicaPlan(replica)));
        plans.settle(done, until, null);
        // A replica that still renews moves its plan itself; this only bounds a liveness answer that was cached.
        plans.settle(live, until, now + RECHECK_MILLIS);
    }

    /** The friends of every user in one read, and every frame in one push. */
    private void notifyFriends(Collection<Long> users, boolean online) {
        if (users.isEmpty()) {
            return;
        }
        var frames = new LinkedHashMap<Long, List<Map<String, Object>>>();
        accounts.friendIds(users).forEach((user, friends) -> {
            Map<String, Object> frame = map(
                    "type",
                    "presence",
                    "data",
                    map("userId", Long.toString(user), "state", online ? "online" : "offline"));
            friends.forEach(friend ->
                    frames.computeIfAbsent(friend, ignored -> new ArrayList<>()).add(frame));
        });
        push.frames(frames);
    }
}
