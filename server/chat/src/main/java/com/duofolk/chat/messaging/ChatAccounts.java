package com.duofolk.chat.messaging;

import com.duofolk.chat.user.UserProfile;
import com.duofolk.chat.user.model.AccountStatus;
import com.duofolk.chat.user.model.UserType;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Account authority; module tests substitute this port, production calls the user service internal API. */
public interface ChatAccounts {
    UserProfile profile(long user);

    boolean friends(long user, long peer);

    /** Every friend ID of each of these users; production asks for up to 100 users in one request. */
    Map<Long, List<Long>> friendIds(Collection<Long> users);

    /** The peers among these that the user has as friends; production asks for all of them in one request. */
    Set<Long> friendsAmong(long user, Collection<Long> peers);

    /** Each user's remark for the peer they are mapped to, for the users who have that peer as a friend. */
    Map<Long, String> remarks(Map<Long, Long> peers);

    /** One user's remarks for those of {@code peers} who are their friends, by peer, in one call. */
    Map<Long, String> remarksOf(long user, Collection<Long> peers);

    /** The profiles of these users, by ID; production asks for up to 500 users in one request. */
    Map<Long, UserProfile> profiles(Collection<Long> users);

    default Map<Long, UserProfile> displayProfiles(Collection<Long> users) {
        return profiles(users);
    }

    /**
     * Display profiles for a latency-critical caller. It may pass a cache write-back to {@code later};
     * the user service now caches its own reads, so the production implementation has nothing to defer.
     */
    default Map<Long, UserProfile> displayProfiles(Collection<Long> users, Consumer<Runnable> later) {
        return displayProfiles(users);
    }

    default void active(long user) {
        requireActive(profiles(List.of(user)).get(user));
    }

    /** The caller is authenticated by the request itself; only viewing as an Agent asks the account service, once. */
    default long perspective(ChatActor actor, String asAgent) {
        if (asAgent == null) {
            return actor.id();
        }
        actor.human();
        long agent = ChatValues.id(asAgent);
        var target = profiles(List.of(agent)).get(agent);
        if (target == null
                || target.type() != UserType.AGENT
                || target.owner() == null
                || !target.owner().id().equals(Long.toString(actor.id()))) {
            throw ChatValues.fail("NOT_FOUND");
        }
        requireActive(target);
        return agent;
    }

    private static void requireActive(UserProfile profile) {
        if (profile == null) {
            throw ChatValues.fail("NOT_FOUND");
        }
        if (profile.status() == AccountStatus.BANNED) {
            throw ChatValues.fail("ACCOUNT_BANNED");
        }
        if (profile.status() != AccountStatus.ACTIVE) {
            throw ChatValues.fail("USER_DEACTIVATED");
        }
    }
}
