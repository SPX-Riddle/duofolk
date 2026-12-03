package com.duofolk.chat.messaging;

import com.duofolk.chat.connection.ConnectionRoutes;
import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.user.UserProfile;

import java.util.List;
import java.util.Map;

/**
 * Implemented by the delivery module in this process. Mutations join the existing conversation
 * transaction, after its row lock. Never perform network calls from those mutations.
 * Inherited AgentConnectionLifecycle callbacks instead coordinate outside transactions.
 */
public interface TurnBridge extends AgentConnectionLifecycle {
    /**
     * What fanout knows about the conversation's Agents before the turn transaction: their profiles and their
     * owners', and the connection routes of each Agent whose account record was read.
     */
    record AgentAccounts(Map<Long, UserProfile> profiles, Map<Long, List<ConnectionRoutes.Route>> routes) {}

    /** Remote account reads happen before entering the conversation transaction. */
    default Map<Long, UserProfile> prepare(long conversation) {
        return Map.of();
    }

    /**
     * The fanout's preparation: {@code records} are the account records of the visible members who are not
     * human, read together with the change stream appends.
     */
    default AgentAccounts prepare(
            long conversation, List<ConversationMemberDO> visible, Map<Long, Map<String, String>> records) {
        return new AgentAccounts(prepare(conversation), Map.of());
    }

    default void fanout(
            long conversation, MessageDO message, List<ConversationMemberDO> members, AgentAccounts accounts) {
        fanout(conversation, message, members, accounts.profiles());
    }

    default void fanout(
            long conversation, MessageDO message, List<ConversationMemberDO> members, Map<Long, UserProfile> profiles) {
        fanout(conversation, message, members);
    }

    /**
     * Starts a new context for the actor's Agents in the caller's transaction, whose first statement it is; the
     * reset notice takes {@code seq}, a number the caller took before the transaction.
     */
    default Map<String, Object> reset(
            ChatActor actor, long conversation, String requestId, Map<Long, UserProfile> profiles, long seq) {
        return reset(actor, conversation, requestId);
    }

    default boolean allowsAgentPush(long agent, Map<String, Object> frame) {
        return false;
    }

    void fanout(long conversation, MessageDO message, List<ConversationMemberDO> members);

    void cancelMessage(long conversation, long message, String reason);

    void cancelMember(long conversation, long user, long membership, String reason);

    void cancelConversation(long conversation, String reason);

    /** Runs its own conversation transactions, so it must be called outside one. */
    void cancelOwnedBy(long owner, String reason);

    List<Map<String, Object>> states(long conversation, long viewer, List<String> turnIds, List<String> messageIds);

    /** The trigger's sender stops a turn; one conditional update, outside any transaction. */
    Map<String, Object> cancel(ChatActor actor, Map<String, Object> request);

    Map<String, Object> reset(ChatActor actor, long conversation, String requestId);

    Map<String, Object> agentFrame(long agent, String connection, String type, Map<String, Object> data);

    void validateFullText(long conversation, long agent, long turn);

    void validateUpload(long conversation, long agent, long turn, String purpose);

    String currentModel(long agent);
}
