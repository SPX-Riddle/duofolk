package com.duofolk.chat.messaging;

import java.time.Instant;
import java.util.List;

/**
 * Delivery connection coordination, called outside database transactions.
 * Implementations must be idempotent by connectionId and fence replacements.
 * Disconnect may arrive without opened, or be retried after an unknown result.
 */
public interface AgentConnectionLifecycle {
    record Session(
            long agentId,
            String connectionId,
            String replicaId,
            String instanceId,
            long accountVersion,
            Instant openedAt) {}

    record Client(String name, String version, String os, String arch) {}

    record Runtime(String kind, String version) {}

    record TurnRef(long conversationId, long turnId) {}
    /** activeTurns are the turns the connector acknowledged and still holds. */
    record Hello(Session session, List<TurnRef> activeTurns, Client client, Runtime runtime) {}

    /** Reconcile the connector's active turns before welcome; no delivery until ready. */
    void agentOpened(Hello hello);

    /** Route is registered and welcome queued. Must ignore a disconnected/replaced session. */
    void agentReady(Session session);

    /** Release only this session; never erase a replacement's state. */
    void agentDisconnected(Session session);
}
