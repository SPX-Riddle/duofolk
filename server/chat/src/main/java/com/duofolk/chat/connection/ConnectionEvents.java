package com.duofolk.chat.connection;

import com.duofolk.chat.user.TicketAuthorization;
import com.duofolk.chat.user.model.ConnectionChannel;
import tools.jackson.databind.JsonNode;

import java.util.Map;

/** All methods may block and must run outside Netty event loops. */
public interface ConnectionEvents {
    TicketAuthorization consume(String ticket, ConnectionChannel channel);

    Map<String, Object> connected(ConnectionContext connection, JsonNode hello);

    default void ready(ConnectionContext connection) {}

    void authorize(ConnectionContext connection);
    /** Recheck recipient-specific visibility on the destination replica before enqueueing a push. */
    default boolean allowsPush(ConnectionContext connection, Map<String, Object> frame) {
        return true;
    }

    Map<String, Object> frame(ConnectionContext connection, JsonNode frame);

    /**
     * Checks the connection like {@link #authorize} and handles the frame. A handler may send the check together
     * with its own first Valkey command, as a web send does with taking its number (09 section 6.2 rule 3).
     */
    default Map<String, Object> checkedFrame(ConnectionContext connection, JsonNode frame) {
        authorize(connection);
        return frame(connection, frame);
    }

    /** A ping already answered with pong; Agent pings carry their active turns. Runs in order with sends. */
    default void heartbeat(ConnectionContext connection, JsonNode frame) {}

    /** Checks the connection like {@link #authorize} and returns the data of the pong that answers its ping. */
    default Map<String, Object> ping(ConnectionContext connection) {
        authorize(connection);
        return Map.of();
    }

    void disconnected(ConnectionContext connection);

    void deliveryAvailable(ConnectionContext connection);

    /** A wakeup for a turn queued in {@code conversation}, or for any queued turn when it is null. */
    default void deliveryAvailable(ConnectionContext connection, Long conversation) {
        deliveryAvailable(connection);
    }
}
