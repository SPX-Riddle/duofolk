package com.duofolk.chat.messaging.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.entity.RecallTargetDO;
import com.duofolk.chat.messaging.entity.SendCheckDO;
import com.duofolk.chat.messaging.entity.SentMemberDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

@Mapper
public interface MessageMapper extends BaseMapper<MessageDO> {
    /**
     * After a delivery, in one round trip: marks the message delivered at {@code version}; when {@code raise}, raises
     * the conversation's {@code last_seq} and activity time (and its @all marker with {@code mentionAll}) to the
     * message; raises {@code reader}'s read position and the {@code mentioned} members' markers to it; and with a
     * {@code sentAt} queues its search index task.
     */
    int markDelivered(
            @Param("conversationId") long conversationId,
            @Param("id") long id,
            @Param("version") long version,
            @Param("seq") long seq,
            @Param("raise") boolean raise,
            @Param("mentionAll") boolean mentionAll,
            @Param("reader") Long reader,
            @Param("mentioned") Collection<Long> mentioned,
            @Param("sentAt") Instant sentAt);

    /** Marks several messages of one conversation delivered, each at the version it was delivered at. */
    int markAllFannedOut(@Param("conversationId") long conversationId, @Param("rows") List<MessageDO> rows);

    List<MessageDO> listUndelivered(@Param("beforeId") long beforeId, @Param("limit") int limit);

    /** System messages with their conversation, ID, number, content and time, in any number of conversations. */
    int insertSystemMessages(@Param("rows") List<MessageDO> rows);

    /**
     * Inserts the user message when its sender may send it at this moment: a member of a direct conversation whose
     * friendship is active, of an active group, or, for a turn reply only, of a system conversation; a message that
     * mentions anyone only in a group, and only when the {@code mentioned} users are all members. Writes nothing when
     * a condition fails; {@link #selectSendCheck} then tells which.
     */
    int insertIfAllowed(
            @Param("row") MessageDO row,
            @Param("replyInSystem") boolean replyInSystem,
            @Param("groupOnly") boolean groupOnly,
            @Param("mentioned") Collection<Long> mentioned);

    /**
     * {@link #insertIfAllowed} and the members who see the message, in one round trip; see {@link SentMemberDO}.
     * {@code knownGroup}: the conversation is a group, so the checks need not read the conversation row.
     */
    List<SentMemberDO> insertReadingMembers(
            @Param("row") MessageDO row,
            @Param("replyInSystem") boolean replyInSystem,
            @Param("groupOnly") boolean groupOnly,
            @Param("mentioned") Collection<Long> mentioned,
            @Param("knownGroup") boolean knownGroup);

    /**
     * {@link #insertReadingMembers} for a send that quotes the sources {@code ids}, with its quote rows, in one
     * request that opens and commits its own transaction; the message also requires every source to be quotable by
     * its sender ({@link #listQuotableBy}). Returns two lists: the {@link SentMemberDO} rows, then the quotable
     * sources. A failure leaves the transaction open on the connection: call {@link #rollBack} on it.
     */
    List<List<?>> insertQuoting(
            @Param("row") MessageDO row,
            @Param("groupOnly") boolean groupOnly,
            @Param("mentioned") Collection<Long> mentioned,
            @Param("knownGroup") boolean knownGroup,
            @Param("ids") List<Long> ids,
            @Param("cutoff") Instant cutoff);

    int rollBack();

    /** What {@link #insertIfAllowed} checked, and the message an earlier attempt of the same request stored. */
    SendCheckDO selectSendCheck(
            @Param("conversationId") long conversationId,
            @Param("senderId") long senderId,
            @Param("requestKind") String requestKind,
            @Param("clientRequestId") String clientRequestId,
            @Param("mentioned") Collection<Long> mentioned);

    int updateContent(
            @Param("conversationId") long conversationId, @Param("id") long id, @Param("content") String content);

    MessageDO lockById(@Param("conversationId") long conversationId, @Param("id") long id);

    /** The message, locked, with the rows its recall checks; only the message row is locked. */
    RecallTargetDO lockForRecall(
            @Param("conversationId") long conversationId, @Param("id") long id, @Param("actorId") long actorId);

    /** The rows derived from a recalled message: its reactions, forwarded entries, quotes and published thinking. */
    int deleteDerived(@Param("conversationId") long conversationId, @Param("id") long id);

    int incrementVersions(@Param("conversationId") long conversationId, @Param("ids") Collection<Long> ids);

    /** Whether this member can see the message, deleted for them or not: from their visible start on. */
    long countVisibleBy(
            @Param("conversationId") long conversationId, @Param("id") long id, @Param("viewer") long viewer);

    MessageDO selectSender(@Param("conversationId") long conversationId, @Param("id") long id);

    MessageDO selectVisible(
            @Param("conversationId") long conversationId,
            @Param("id") long id,
            @Param("visibleFromSeq") long visibleFromSeq);

    long countVisibleSince(
            @Param("conversationId") long conversationId,
            @Param("id") long id,
            @Param("visibleFromSeq") long visibleFromSeq);

    /** The sources among {@code ids} that this member may quote or forward; none when they are not a member. */
    List<MessageDO> listQuotableBy(
            @Param("conversationId") long conversationId,
            @Param("ids") Collection<Long> ids,
            @Param("viewer") long viewer,
            @Param("cutoff") Instant cutoff);

    MessageDO selectQuotable(
            @Param("conversationId") long conversationId,
            @Param("id") long id,
            @Param("visibleFromSeq") long visibleFromSeq,
            @Param("cutoff") Instant cutoff,
            @Param("userId") long userId);

    List<MessageDO> listByIds(@Param("conversationId") long conversationId, @Param("ids") Collection<Long> ids);

    List<MessageDO> listHistory(
            @Param("conversationId") long conversationId,
            @Param("low") long low,
            @Param("high") long high,
            @Param("ascending") boolean ascending,
            @Param("limit") int limit);

    List<MessageDO> listForFanout(
            @Param("conversationId") long conversationId, @Param("afterSeq") long afterSeq, @Param("limit") int limit);

    List<MessageDO> listMentions(
            @Param("conversationId") long conversationId,
            @Param("start") long start,
            @Param("userId") long userId,
            @Param("userIdText") String userIdText,
            @Param("cutoff") Instant cutoff,
            @Param("limit") int limit);

    MessageDO selectRetainedRequest(
            @Param("conversationId") long conversationId,
            @Param("senderId") long senderId,
            @Param("requestKind") String requestKind,
            @Param("clientRequestId") String clientRequestId);

    int incrementVersion(@Param("conversationId") long conversationId, @Param("id") long id);

    int recall(@Param("conversationId") long conversationId, @Param("id") long id);

    MessageDO selectMessage(@Param("conversationId") long conversationId, @Param("id") long id);

    List<MessageDO> listTurnHistory(
            @Param("conversationId") long conversationId,
            @Param("fromSeq") long fromSeq,
            @Param("beforeSeq") long beforeSeq,
            @Param("cutoff") Instant cutoff,
            @Param("agentId") long agentId,
            @Param("limit") int limit);

    long countLive(@Param("conversationId") long conversationId, @Param("id") long id, @Param("cutoff") Instant cutoff);

    long countVisibleTo(
            @Param("viewer") long viewer,
            @Param("conversationId") long conversationId,
            @Param("id") long id,
            @Param("cutoff") Instant cutoff);

    List<String> listRetainedMonths(@Param("years") int years);

    List<MessageDO> listForIndex(
            @Param("cursorConversation") long cursorConversation, @Param("cursorMessage") long cursorMessage);

    long countBetween(@Param("from") Instant from, @Param("to") Instant to);
}
