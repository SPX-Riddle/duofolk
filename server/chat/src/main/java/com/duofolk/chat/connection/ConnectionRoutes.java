package com.duofolk.chat.connection;

import com.duofolk.chat.user.model.ConnectionChannel;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

public interface ConnectionRoutes extends AutoCloseable {
    record Route(String connection, String replica, long openedAt, ConnectionChannel channel) {}

    void start(String replica, Consumer<String> receive);

    List<Route> register(ConnectionContext connection);

    void remove(ConnectionContext connection);

    List<Route> routes(long user);

    /** Routes of several users; implementations read them in one round trip. */
    default Map<Long, List<Route>> routes(Collection<Long> users) {
        var result = new LinkedHashMap<Long, List<Route>>();
        users.forEach(user -> result.put(user, routes(user)));
        return result;
    }

    /** The replicas among these that still renew their liveness. */
    default Set<String> live(Set<String> replicas) {
        return replicas;
    }

    /**
     * For each of these replicas that stopped renewing its liveness: the users who had a route on it and now have
     * none on a live replica. Their routes on it are removed. Replicas that still renew are absent.
     */
    default Map<String, Set<Long>> stranded(Collection<String> replicas) {
        return Map.of();
    }

    /** Drops what is kept about these stopped replicas' routes, once their users' announcements are planned. */
    default void forget(Collection<String> replicas) {}

    void publish(String replica, String message);

    void renew(String replica);

    void close();
}
