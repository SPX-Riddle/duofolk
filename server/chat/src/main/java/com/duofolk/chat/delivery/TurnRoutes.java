package com.duofolk.chat.delivery;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/**
 * Per-replica memory of turns in flight on local Agent connections. Live
 * events are forwarded from it without database work, and pings are compared
 * with it so only a mismatch reaches the database. Losing it is harmless:
 * entries are reloaded on demand and a reconnect reconciles from the database.
 */
final class TurnRoutes {
    /** {@code version} is the turn's state version when it was sent, while it was still queued. */
    record Route(
            long agent,
            long conversation,
            long turn,
            Long viewer,
            Long owner,
            long trigger,
            long version,
            String connection,
            Instant sentAt,
            Instant ackedAt,
            boolean cancelled) {
        String key() {
            return key(agent, conversation, turn);
        }

        static String key(long agent, long conversation, long turn) {
            return agent + ":" + conversation + ":" + turn;
        }

        Route on(String value, Instant now) {
            return new Route(
                    agent, conversation, turn, viewer, owner, trigger, version, value, now, ackedAt, cancelled);
        }

        Route acked(Instant now) {
            return new Route(
                    agent, conversation, turn, viewer, owner, trigger, version, connection, sentAt, now, cancelled);
        }

        Route stopped() {
            return new Route(
                    agent, conversation, turn, viewer, owner, trigger, version, connection, sentAt, ackedAt, true);
        }
    }

    private final Map<String, Route> turns = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> connections = new ConcurrentHashMap<>();

    Route get(long agent, long conversation, long turn) {
        return turns.get(Route.key(agent, conversation, turn));
    }

    void put(Route route) {
        var old = turns.put(route.key(), route);
        if (old != null && !old.connection().equals(route.connection())) {
            members(old.connection()).remove(route.key());
        }
        members(route.connection()).add(route.key());
    }

    void update(long agent, long conversation, long turn, UnaryOperator<Route> change) {
        turns.computeIfPresent(Route.key(agent, conversation, turn), (key, route) -> change.apply(route));
    }

    void remove(long agent, long conversation, long turn) {
        var old = turns.remove(Route.key(agent, conversation, turn));
        if (old != null) {
            members(old.connection()).remove(old.key());
        }
    }

    void drop(String connection) {
        var keys = connections.remove(connection);
        if (keys != null) {
            for (String key : keys) {
                turns.computeIfPresent(key, (k, route) -> route.connection().equals(connection) ? null : route);
            }
        }
    }

    /**
     * Turns this connection should still hold but did not report. Acknowledged or
     * cancelled turns qualify once their last change is older than the cutoff.
     */
    List<Route> missing(String connection, Set<String> reported, Instant before) {
        var result = new ArrayList<Route>();
        for (String key : members(connection)) {
            var route = turns.get(key);
            if (route == null || reported.contains(key) || !connection.equals(route.connection())) {
                continue;
            }
            Instant changed = route.ackedAt() != null ? route.ackedAt() : route.cancelled() ? route.sentAt() : null;
            if (changed != null && changed.isBefore(before)) {
                result.add(route);
            }
        }
        return result;
    }
    /** Reported turns that the server already cancelled, so the stop request is repeated. */
    List<Route> cancelledAmong(String connection, Set<String> reported) {
        var result = new ArrayList<Route>();
        for (String key : reported) {
            var route = turns.get(key);
            if (route != null && route.cancelled() && connection.equals(route.connection())) {
                result.add(route);
            }
        }
        return result;
    }

    private Set<String> members(String connection) {
        return connections.computeIfAbsent(connection, c -> ConcurrentHashMap.newKeySet());
    }
}
