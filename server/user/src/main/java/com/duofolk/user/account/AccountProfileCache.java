package com.duofolk.user.account;

import com.duofolk.user.account.entity.UserProfileRow;
import com.duofolk.user.account.mapper.UserMapper;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * The public profile of every user and the human {@code /me} answer, versioned by the account's
 * status and profile versions. A change to either raises a version in its own transaction and
 * fences both entries there, so a fill that read the database earlier cannot revive stale data.
 */
@Component
public class AccountProfileCache {
    private static final Duration PUBLIC_TTL = Duration.ofMinutes(10);
    private static final Duration SELF_TTL = Duration.ofMinutes(10);
    private final VersionedCache cache;
    private final UserMapper users;

    public AccountProfileCache(VersionedCache cache, UserMapper users) {
        this.cache = cache;
        this.users = users;
    }

    public Map<String, Object> profile(long id) {
        return cache.get(profileKey(id));
    }

    public void fillProfile(long id, long statusVersion, long profileVersion, Map<String, Object> data) {
        cache.fill(profileKey(id), statusVersion, profileVersion, data, PUBLIC_TTL);
    }

    public Map<String, Object> self(long id) {
        return cache.get(selfKey(id));
    }

    public void fillSelf(long id, long statusVersion, long profileVersion, Map<String, Object> data) {
        cache.fill(selfKey(id), statusVersion, profileVersion, data, SELF_TTL);
    }

    /**
     * The markers of these accounts' entries at their current versions, read in one statement; written inside the
     * transaction that changed the accounts, after their versions were raised.
     */
    public List<VersionedCache.Fence> fences(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        var fences = new ArrayList<VersionedCache.Fence>();
        for (var row : users.cacheVersions(List.copyOf(ids))) {
            fences.addAll(fences(row));
        }
        return fences;
    }

    /** The markers of one account's entries at the versions of a row read after the change. */
    public List<VersionedCache.Fence> fences(UserProfileRow row) {
        long id = row.getId();
        return List.of(
                VersionedCache.Fence.of(profileKey(id), row.getStatusVersion(), row.getProfileVersion(), PUBLIC_TTL),
                VersionedCache.Fence.of(selfKey(id), row.getStatusVersion(), row.getProfileVersion(), SELF_TTL));
    }

    static String profileKey(long id) {
        return "user:profile:{" + id + "}";
    }

    static String selfKey(long id) {
        return "user:me:{" + id + "}";
    }
}
