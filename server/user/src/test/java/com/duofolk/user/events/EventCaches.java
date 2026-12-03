package com.duofolk.user.events;

import com.duofolk.user.account.AccountProfileCache;
import com.duofolk.user.account.VersionedCache;
import com.duofolk.user.agent.AgentDirectory;
import com.duofolk.user.auth.AgentCredentialCache;
import com.duofolk.user.friend.FriendDirectory;

/** Wires the caches an event fences, as the application context does, for tests without Spring. */
public final class EventCaches {
    private EventCaches() {}

    public static UserEvents fencing(
            UserEvents events,
            VersionedCache cache,
            AccountProfileCache profiles,
            AgentCredentialCache credentials,
            AgentDirectory agents,
            FriendDirectory friends) {
        events.setVersionedCache(cache);
        events.setProfileCache(profiles);
        events.setAgentCredentialCache(credentials);
        events.setAgentDirectory(agents);
        events.setFriendDirectory(friends);
        return events;
    }
}
