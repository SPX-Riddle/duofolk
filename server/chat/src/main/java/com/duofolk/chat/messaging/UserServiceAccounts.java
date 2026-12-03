package com.duofolk.chat.messaging;

import com.duofolk.chat.user.FriendCheckRequest;
import com.duofolk.chat.user.UserProfile;
import com.duofolk.chat.user.UserServiceClient;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;

/** Accounts and friendships from the user service; its batch reads are cached by that service. */
@Component
public class UserServiceAccounts implements ChatAccounts {
    /** The user service accepts at most this many ids per batch request. */
    private static final int BATCH = 500;
    /** The user service lists the friends of at most this many users per request. */
    private static final int LISTS_BATCH = 100;

    private final UserServiceClient client;

    public UserServiceAccounts(UserServiceClient client) {
        this.client = client;
    }

    @Override
    public UserProfile profile(long user) {
        return client.profiles(List.of(Long.toString(user))).stream()
                .findFirst()
                .orElseThrow(() -> fail("NOT_FOUND"));
    }

    @Override
    public Map<Long, UserProfile> profiles(Collection<Long> users) {
        var ids = new ArrayList<>(new LinkedHashSet<>(users));
        var result = new LinkedHashMap<Long, UserProfile>();
        for (int offset = 0; offset < ids.size(); offset += BATCH) {
            client.profiles(ids.subList(offset, Math.min(ids.size(), offset + BATCH)).stream()
                            .map(Object::toString)
                            .toList())
                    .forEach(p -> result.put(id(p.id()), p));
        }
        return result;
    }

    @Override
    public Map<Long, UserProfile> displayProfiles(Collection<Long> users) {
        return profiles(users);
    }

    /** The user service caches these itself, so there is nothing to write back later. */
    @Override
    public Map<Long, UserProfile> displayProfiles(Collection<Long> users, Consumer<Runnable> later) {
        return profiles(users);
    }

    @Override
    public boolean friends(long user, long peer) {
        return client.friends(Long.toString(user), Long.toString(peer)).friends();
    }

    @Override
    public Set<Long> friendsAmong(long user, Collection<Long> peers) {
        var ids = new ArrayList<>(new LinkedHashSet<>(peers));
        var result = new HashSet<Long>();
        for (int offset = 0; offset < ids.size(); offset += BATCH) {
            var pairs = ids.subList(offset, Math.min(ids.size(), offset + BATCH)).stream()
                    .map(peer -> new FriendCheckRequest.Pair(Long.toString(user), Long.toString(peer)))
                    .toList();
            for (var answer : client.friends(pairs)) {
                if (answer.friends()) {
                    result.add(id(answer.friendId()));
                }
            }
        }
        return result;
    }

    /**
     * One request per 100 users; a user with more friends than one page holds (the friend limit) is asked for again
     * with the others still unfinished, so the requests grow with pages, not with users.
     */
    @Override
    public Map<Long, List<Long>> friendIds(Collection<Long> users) {
        var result = new LinkedHashMap<Long, List<Long>>();
        var cursors = new LinkedHashMap<Long, String>();
        for (long user : users) {
            result.put(user, new ArrayList<>());
            cursors.put(user, "0");
        }
        while (!cursors.isEmpty()) {
            var pending = new ArrayList<>(cursors.entrySet());
            cursors = new LinkedHashMap<>();
            for (int offset = 0; offset < pending.size(); offset += LISTS_BATCH) {
                var request = new LinkedHashMap<String, String>();
                pending.subList(offset, Math.min(pending.size(), offset + LISTS_BATCH))
                        .forEach(cursor -> request.put(Long.toString(cursor.getKey()), cursor.getValue()));
                for (var list : client.friendLists(request)) {
                    long user = id(list.userId());
                    var ids = result.computeIfAbsent(user, ignored -> new ArrayList<>());
                    list.friendIds().forEach(friend -> ids.add(id(friend)));
                    if (list.next() != null) {
                        cursors.put(user, list.next());
                    }
                }
            }
        }
        return result;
    }

    @Override
    public Map<Long, String> remarks(Map<Long, Long> peers) {
        if (peers.isEmpty()) {
            return Map.of();
        }
        var pairs = new ArrayList<Map<String, String>>();
        peers.forEach(
                (user, peer) -> pairs.add(Map.of("userId", Long.toString(user), "friendId", Long.toString(peer))));
        var result = new HashMap<Long, String>();
        for (var remark : client.friendRemarks(pairs)) {
            long user = id(remark.userId());
            if (Long.valueOf(id(remark.friendId())).equals(peers.get(user))) {
                result.put(user, remark.remark());
            }
        }
        return result;
    }

    @Override
    public Map<Long, String> remarksOf(long user, Collection<Long> peers) {
        var ids = new ArrayList<>(new LinkedHashSet<>(peers));
        var result = new HashMap<Long, String>();
        for (int offset = 0; offset < ids.size(); offset += BATCH) {
            var pairs = ids.subList(offset, Math.min(ids.size(), offset + BATCH)).stream()
                    .map(peer -> Map.of("userId", Long.toString(user), "friendId", Long.toString(peer)))
                    .toList();
            for (var remark : client.friendRemarks(pairs)) {
                if (id(remark.userId()) == user) {
                    result.put(id(remark.friendId()), remark.remark());
                }
            }
        }
        return result;
    }
}
