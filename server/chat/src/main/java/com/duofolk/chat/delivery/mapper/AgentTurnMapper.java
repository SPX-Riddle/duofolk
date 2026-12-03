package com.duofolk.chat.delivery.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.delivery.entity.AgentTurnDO;
import com.duofolk.chat.delivery.entity.TurnResultLockDO;
import com.duofolk.chat.delivery.entity.TurnTriggerDO;
import com.duofolk.chat.delivery.model.TurnState;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

/** Turns are always addressed through their conversation, except the per-Agent queue scans. */
@Mapper
public interface AgentTurnMapper extends BaseMapper<AgentTurnDO> {

    long countThinking(
            @Param("conversationId") long conversationId, @Param("turnId") long turnId, @Param("since") Instant since);

    AgentTurnDO find(@Param("conversationId") long conversationId, @Param("turnId") long turnId);

    int insertTurn(AgentTurnDO turn);

    /** The unfinished turns this message started; read without a lock, as {@link #lockUnfinished} candidates. */
    List<AgentTurnDO> listOpenByTrigger(
            @Param("conversationId") long conversationId, @Param("triggerMessageId") long triggerMessageId);

    /** The unfinished turns the member runs or triggered under this membership. */
    List<AgentTurnDO> listOpenForMembership(
            @Param("conversationId") long conversationId,
            @Param("userId") long userId,
            @Param("membershipId") long membershipId);

    List<AgentTurnDO> listOpenByConversation(@Param("conversationId") long conversationId);

    /** Those of these turns still unfinished, locked in turn order, as they are now. */
    List<AgentTurnDO> lockUnfinished(
            @Param("conversationId") long conversationId, @Param("turnIds") Collection<Long> turnIds);

    /** Stops these turns, which the caller locked unfinished; one statement. */
    int cancelLocked(
            @Param("conversationId") long conversationId,
            @Param("turnIds") Collection<Long> turnIds,
            @Param("reason") String reason,
            @Param("now") Instant now);

    List<AgentTurnDO> listOpenByAgents(
            @Param("conversationId") long conversationId, @Param("agentIds") Collection<Long> agentIds);

    List<AgentTurnDO> listForViewer(
            @Param("conversationId") long conversationId,
            @Param("viewer") long viewer,
            @Param("turnIds") Collection<String> turnIds,
            @Param("messageIds") Collection<String> messageIds);

    /** Stops the turn if it is still running at {@code stateVersion}. */
    int cancel(
            @Param("conversationId") long conversationId,
            @Param("turnId") long turnId,
            @Param("reason") String reason,
            @Param("stateVersion") long stateVersion,
            @Param("now") Instant now);

    int clearModelForTrigger(
            @Param("conversationId") long conversationId, @Param("triggerMessageId") long triggerMessageId);

    List<AgentTurnDO> listSendable(
            @Param("conversationId") long conversationId, @Param("agentId") long agentId, @Param("limit") int limit);

    TurnTriggerDO selectTrigger(
            @Param("conversationId") long conversationId,
            @Param("messageId") long messageId,
            @Param("senderId") Long senderId,
            @Param("senderMembershipId") Long senderMembershipId);

    int claim(
            @Param("conversationId") long conversationId,
            @Param("turnId") long turnId,
            @Param("connection") String connection,
            @Param("now") Instant now);

    int markSent(
            @Param("conversationId") long conversationId,
            @Param("turnId") long turnId,
            @Param("connection") String connection,
            @Param("sentAt") Instant sentAt);

    int moveConnection(
            @Param("conversationId") long conversationId,
            @Param("turnId") long turnId,
            @Param("connection") String connection);

    int acknowledge(
            @Param("conversationId") long conversationId,
            @Param("turnId") long turnId,
            @Param("connection") String connection,
            @Param("now") Instant now);

    /** Moves the queued turn sent at {@code stateVersion} to processing; 0 when anything changed since. */
    int acknowledgeQueued(
            @Param("conversationId") long conversationId,
            @Param("turnId") long turnId,
            @Param("agentId") long agentId,
            @Param("stateVersion") long stateVersion,
            @Param("connection") String connection,
            @Param("now") Instant now);

    int setResultDigest(
            @Param("conversationId") long conversationId, @Param("turnId") long turnId, @Param("digest") String digest);

    int setModel(
            @Param("conversationId") long conversationId, @Param("turnId") long turnId, @Param("model") String model);

    TurnResultLockDO findForResult(
            @Param("conversationId") long conversationId,
            @Param("turnId") long turnId,
            @Param("cutoff") Instant cutoff);

    int completeAndRelease(
            @Param("conversationId") long conversationId,
            @Param("turnId") long turnId,
            @Param("state") TurnState state,
            @Param("digest") String digest,
            @Param("replyMessageId") Long replyMessageId,
            @Param("error") String error,
            @Param("model") String model,
            @Param("now") Instant now);

    int finish(
            @Param("conversationId") long conversationId,
            @Param("turnId") long turnId,
            @Param("state") TurnState state,
            @Param("error") String error,
            @Param("now") Instant now);

    int release(@Param("conversationId") long conversationId, @Param("turnId") long turnId);

    List<AgentTurnDO> listInFlight(@Param("agentId") long agentId);

    List<AgentTurnDO> listWaiting(@Param("createdBefore") Instant createdBefore);

    List<AgentTurnDO> listUnfinishedForOwner(@Param("ownerId") long ownerId);

    List<AgentTurnDO> listUnconfirmedStops(@Param("updatedBefore") Instant updatedBefore);

    List<Long> listQueuedAgents();

    List<Long> listPendingConversations(@Param("agentId") long agentId);

    List<AgentTurnDO> listDueResends(
            @Param("agentId") long agentId, @Param("connection") String connection, @Param("before") Instant before);

    List<AgentTurnDO> listInterrupted(@Param("generation") long generation);

    long countQueued();

    long countAllInFlight();

    long countFromAgents();
}
