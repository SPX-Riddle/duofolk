package com.duofolk.chat.connection;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public interface ConnectionPush {
    void user(long user, Map<String, Object> frame);

    /** A frame per user, pushed together. */
    default void users(Map<Long, Map<String, Object>> frames) {
        frames.forEach(this::user);
    }

    /** Any number of frames per user, pushed together. */
    default void frames(Map<Long, List<Map<String, Object>>> frames) {
        frames.forEach((user, list) -> list.forEach(frame -> user(user, frame)));
    }

    /** A frame for a user whose routes the caller already read. */
    record Delivery(long user, List<ConnectionRoutes.Route> routes, Map<String, Object> frame) {}

    /** Pushes frames along routes that were read with them, so no route read is repeated. */
    default void deliver(List<Delivery> deliveries) {
        deliveries.forEach(d -> user(d.user(), d.frame()));
    }

    void connection(long user, String connection, Map<String, Object> frame);

    /**
     * A frame the caller built and checked on the replica that holds the connection: it is queued on the
     * connection directly, without the recheck a routed frame gets. A connection elsewhere gets it routed.
     */
    default void direct(long user, String connection, Map<String, Object> frame) {
        connection(user, connection, frame);
    }

    void closeConnection(long user, String connection, int code);

    void close(long user, String credentialId, Long maximumVersion, String exceptCredential, int code);

    void deliveryAvailable(long agent);

    /**
     * Wakes the Agent's connections along routes read with its account record, for a turn queued in the
     * conversation; the default reads the routes again.
     */
    default void deliveryAvailable(long agent, long conversation, List<ConnectionRoutes.Route> routes) {
        deliveryAvailable(agent);
    }

    boolean online(long user);

    /** The users among these with at least one connection. */
    default Set<Long> online(Collection<Long> users) {
        return users.stream().filter(this::online).collect(Collectors.toSet());
    }

    /** See {@link ConnectionRoutes#stranded}. */
    default Map<String, Set<Long>> stranded(Collection<String> replicas) {
        return Map.of();
    }

    /** See {@link ConnectionRoutes#forget}. */
    default void forget(Collection<String> replicas) {}

    List<String> connections(long user);
}
