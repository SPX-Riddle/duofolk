package com.duofolk.user.friend;

import com.duofolk.common.redis.ScriptedRedis;
import com.duofolk.user.account.VersionedCache;
import com.duofolk.user.account.mapper.UserMapper;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.friend.entity.FriendDirectoryRow;
import com.duofolk.user.friend.mapper.FriendMapper;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The friends of each user, cached in one hash per user ({@code user:friendship:{id}}) with one field per question:
 *
 * <ul>
 *   <li>{@code s}, the user's state: whether it is active;
 *   <li>one field per friend ID: whether that user is a friend, and the remark kept for it;
 *   <li>{@code l}, the complete list of friends with their remarks.
 * </ul>
 *
 * <p>Every field is a {@link VersionedCache} entry at the user's status and relation versions when it was read. A
 * field counts only while {@code s} holds data and the field's versions are not older than those of {@code s}, so
 * fencing {@code s} (a status change) retires the whole hash, while a change of one friendship raises the relation
 * version and fences only that friend's field and {@code l}. A read never asks MySQL for a version: the fields
 * carry them. A change fences inside its own transaction, so a late fill cannot revive a removed friendship.
 */
@Service
public class FriendDirectory {
    /** One friendship question: does {@code userId} have {@code friendId} as a friend in both directions? */
    public record Pair(long userId, long friendId) {}

    /** The answer to a {@link Pair}, in request order. */
    public record Check(String userId, String friendId, boolean friends, String reason) {
        static Check no(Pair pair) {
            return new Check(Long.toString(pair.userId()), Long.toString(pair.friendId()), false, "NOT_FRIENDS");
        }
    }

    /** One user's remark for one friend. */
    public record Remark(long userId, long friendId, String remark) {}

    /** One page of a user's friend IDs; {@code next} is the last ID when more remain, otherwise null. */
    public record Page(long userId, List<Long> friendIds, Long next) {}

    /** Where one user's page of {@link #lists} starts: after the friend ID {@code after}, 0 for the first page. */
    public record Cursor(long userId, long after) {}

    /** A change of {@code user}'s friendship with {@code friend}, at the versions it left behind. */
    public record Edge(long user, long friend, long statusVersion, long relationVersion) {}

    static final String STATE = "s";
    static final String LIST = "l";
    /** The friend limit: one page of {@link #lists} holds every friend of nearly every user. */
    public static final int LIST_PAGE = 2000;

    private static final Duration TTL = Duration.ofMinutes(5);
    private static final int BATCH = 500;
    private final UserMapper users;
    private final FriendMapper friends;
    private final VersionedCache cache;

    public FriendDirectory(UserMapper users, FriendMapper friends, ScriptedRedis redis) {
        this.users = users;
        this.friends = friends;
        this.cache = new VersionedCache(redis);
    }

    /** Messaging requires both users to still list each other; removal is one-way. */
    public boolean friends(long userId, long friendId) {
        return check(List.of(new Pair(userId, friendId))).getFirst().friends();
    }

    /** Answers many pairs from one cache read of the needed fields and at most one database query. */
    public List<Check> check(List<Pair> pairs) {
        if (pairs.isEmpty()) {
            return List.of();
        }
        var needed = new LinkedHashMap<Long, Set<Long>>();
        for (var pair : pairs) {
            needed.computeIfAbsent(pair.userId(), id -> new LinkedHashSet<>()).add(pair.friendId());
            needed.computeIfAbsent(pair.friendId(), id -> new LinkedHashSet<>()).add(pair.userId());
        }
        var known = edges(needed);
        var result = new ArrayList<Check>(pairs.size());
        for (var pair : pairs) {
            var user = known.get(pair.userId());
            var friend = known.get(pair.friendId());
            boolean friends = user != null
                    && friend != null
                    && user.active()
                    && friend.active()
                    && user.friends().containsKey(pair.friendId())
                    && friend.friends().containsKey(pair.userId());
            result.add(
                    friends
                            ? new Check(Long.toString(pair.userId()), Long.toString(pair.friendId()), true, null)
                            : Check.no(pair));
        }
        return result;
    }

    /** Each pair's remark, only where the user still has that friend. */
    public List<Remark> remarks(List<Pair> pairs) {
        if (pairs.isEmpty()) {
            return List.of();
        }
        var needed = new LinkedHashMap<Long, Set<Long>>();
        pairs.forEach(pair -> needed.computeIfAbsent(pair.userId(), id -> new LinkedHashSet<>())
                .add(pair.friendId()));
        var known = edges(needed);
        var result = new ArrayList<Remark>();
        for (var pair : pairs) {
            var user = known.get(pair.userId());
            if (user != null && user.friends().containsKey(pair.friendId())) {
                result.add(new Remark(
                        pair.userId(), pair.friendId(), user.friends().get(pair.friendId())));
            }
        }
        return result;
    }

    /**
     * One page of friend IDs for each user, after that user's cursor, in the order given; one cache read for all
     * of them, and one statement and one fill for those the cache misses.
     */
    public List<Page> lists(List<Cursor> cursors) {
        if (cursors.isEmpty()) {
            return List.of();
        }
        var known = complete(cursors.stream().map(Cursor::userId).toList());
        var result = new ArrayList<Page>(cursors.size());
        for (var cursor : cursors) {
            var entry = known.get(cursor.userId());
            var ids = entry == null
                    ? List.<Long>of()
                    : entry.friends().keySet().stream()
                            .filter(id -> id > cursor.after())
                            .sorted()
                            .toList();
            var page = ids.size() > LIST_PAGE ? ids.subList(0, LIST_PAGE) : ids;
            result.add(new Page(cursor.userId(), page, ids.size() > LIST_PAGE ? page.getLast() : null));
        }
        return result;
    }

    /**
     * Fences the friend's field and the list of each changed user in one round trip; call inside the changing
     * transaction, after the relation versions were raised, and let a failure abort it.
     */
    public void edgesChanged(Collection<Edge> edges) {
        var entries = new ArrayList<VersionedCache.Entry>();
        var lists = new LinkedHashMap<Long, Edge>();
        for (var edge : edges) {
            entries.add(VersionedCache.Entry.of(
                    key(edge.user()),
                    Long.toString(edge.friend()),
                    edge.statusVersion(),
                    edge.relationVersion(),
                    null));
            lists.put(edge.user(), edge);
        }
        lists.values()
                .forEach(edge -> entries.add(VersionedCache.Entry.of(
                        key(edge.user()), LIST, edge.statusVersion(), edge.relationVersion(), null)));
        cache.fenceAll(entries, TTL);
    }

    /**
     * Retires the whole hash of users whose status changed, or whose friendships changed in ways not named one by
     * one, reading their versions in one query; call inside the changing transaction.
     */
    public void statusChanged(List<Long> userIds) {
        cache.fenceAll(statusFences(userIds));
    }

    /** The markers {@link #statusChanged} writes, for a change that writes them with other caches' markers. */
    public List<VersionedCache.Fence> statusFences(Collection<Long> userIds) {
        if (userIds.isEmpty()) {
            return List.of();
        }
        return users.relationVersions(List.copyOf(userIds)).stream()
                .map(row -> VersionedCache.Fence.of(
                        key(row.getId()), STATE, row.getStatusVersion(), row.getRelationVersion(), TTL))
                .toList();
    }

    /**
     * For each needed user that exists: whether it is active, and which of the needed friends it has, with the
     * remarks. The cache answers with one HMGET per user; the users it cannot answer are read in one statement.
     */
    private Map<Long, Known> edges(Map<Long, Set<Long>> needed) {
        var fields = new LinkedHashMap<String, List<String>>();
        needed.forEach((user, wanted) -> {
            var names = new ArrayList<String>();
            names.add(STATE);
            wanted.forEach(friend -> names.add(Long.toString(friend)));
            fields.put(key(user), names);
        });
        var cached = cache.getFields(fields);
        var result = new LinkedHashMap<Long, Known>();
        // Each user the cache could not answer, and whether its state must be filled too.
        var missing = new LinkedHashMap<Long, Boolean>();
        needed.forEach((user, wanted) -> {
            var stored = cached.getOrDefault(key(user), Map.of());
            var state = stored.get(STATE);
            if (state == null || state.data() == null) {
                missing.put(user, true);
                return;
            }
            var answers = new HashMap<Long, String>();
            for (long friend : wanted) {
                var field = stored.get(Long.toString(friend));
                if (!current(field, state)) {
                    missing.put(user, false);
                    return;
                }
                if (Boolean.TRUE.equals(field.data().get("friend"))) {
                    answers.put(friend, (String) field.data().get("remark"));
                }
            }
            result.put(user, new Known(Boolean.TRUE.equals(state.data().get("active")), answers));
        });
        var ids = new ArrayList<>(missing.keySet());
        for (int offset = 0; offset < ids.size(); offset += BATCH) {
            var page = ids.subList(offset, Math.min(ids.size(), offset + BATCH));
            var friendIds = new ArrayList<>(new LinkedHashSet<>(
                    page.stream().flatMap(id -> needed.get(id).stream()).toList()));
            var fills = new ArrayList<VersionedCache.Entry>();
            read(friends.edges(page, friendIds)).forEach((user, row) -> {
                var known = row.known();
                if (missing.get(user)) {
                    fills.add(row.entry(user, STATE, Map.of("active", known.active())));
                }
                var answers = new HashMap<Long, String>();
                for (long friend : needed.get(user)) {
                    boolean has = known.friends().containsKey(friend);
                    var data = new LinkedHashMap<String, Object>();
                    data.put("friend", has);
                    if (has) {
                        String remark = known.friends().get(friend);
                        answers.put(friend, remark);
                        data.put("remark", remark);
                    }
                    fills.add(row.entry(user, Long.toString(friend), data));
                }
                result.put(user, new Known(known.active(), answers));
            });
            cache.fillAll(fills, TTL);
        }
        return result;
    }

    /**
     * Each user's state and complete list: one cache read for all of them, then one statement and one fill for
     * those the cache misses. Users that do not exist are absent.
     */
    private Map<Long, Known> complete(Collection<Long> users) {
        var fields = new LinkedHashMap<String, List<String>>();
        users.forEach(user -> fields.put(key(user), List.of(STATE, LIST)));
        var cached = cache.getFields(fields);
        var result = new LinkedHashMap<Long, Known>();
        // Each user the cache could not answer, and whether its state must be filled too.
        var missing = new LinkedHashMap<Long, Boolean>();
        for (long user : new LinkedHashSet<>(users)) {
            var stored = cached.getOrDefault(key(user), Map.of());
            var state = stored.get(STATE);
            var list = stored.get(LIST);
            if (state != null && state.data() != null && current(list, state)) {
                var listed = new LinkedHashMap<Long, String>();
                if (list.data().get("friends") instanceof Map<?, ?> map) {
                    map.forEach((id, remark) -> listed.put(Long.parseLong(id.toString()), (String) remark));
                }
                result.put(user, new Known(Boolean.TRUE.equals(state.data().get("active")), listed));
            } else {
                missing.put(user, state == null || state.data() == null);
            }
        }
        if (missing.isEmpty()) {
            return result;
        }
        var fills = new ArrayList<VersionedCache.Entry>();
        read(friends.directory(new ArrayList<>(missing.keySet()))).forEach((user, row) -> {
            if (missing.get(user)) {
                fills.add(row.entry(user, STATE, Map.of("active", row.known().active())));
            }
            var listed = new LinkedHashMap<String, String>();
            row.known().friends().forEach((id, remark) -> listed.put(Long.toString(id), remark));
            fills.add(row.entry(user, LIST, Map.of("friends", listed)));
            result.put(user, row.known());
        });
        cache.fillAll(fills, TTL);
        return result;
    }

    /** A field counts only with data and at versions not older than the user's state. */
    private static boolean current(VersionedCache.Versioned field, VersionedCache.Versioned state) {
        return field != null && field.data() != null && field.a() >= state.a() && field.b() >= state.b();
    }

    /** The rows of each user: its versions, whether it is active and its friends among the rows read. */
    private static Map<Long, Read> read(List<FriendDirectoryRow> rows) {
        var result = new LinkedHashMap<Long, Read>();
        for (var row : rows) {
            var read = result.computeIfAbsent(
                    row.getId(),
                    id -> new Read(
                            row.getStatusVersion(),
                            row.getRelationVersion(),
                            new Known(row.getStatus() == AccountStatus.ACTIVE, new LinkedHashMap<>())));
            if (row.getFriendId() != null) {
                read.known().friends().put(row.getFriendId(), row.getRemark());
            }
        }
        return result;
    }

    static String key(long userId) {
        return "user:friendship:{" + userId + "}";
    }

    /** What is known about one user: whether it is active, and friends with their remarks. */
    private record Known(boolean active, Map<Long, String> friends) {}

    /** One user as the database answered, at its versions. */
    private record Read(long statusVersion, long relationVersion, Known known) {
        VersionedCache.Entry entry(long user, String field, Map<String, Object> data) {
            return VersionedCache.Entry.of(key(user), field, statusVersion, relationVersion, data);
        }
    }
}
