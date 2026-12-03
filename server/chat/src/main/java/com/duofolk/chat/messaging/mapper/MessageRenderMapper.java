package com.duofolk.chat.messaging.mapper;

import com.duofolk.chat.delivery.entity.AgentTurnDO;
import com.duofolk.chat.messaging.entity.MessageAttachmentDO;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.entity.MessageQuoteDO;
import com.duofolk.chat.messaging.entity.MessageReactionDO;
import com.duofolk.chat.messaging.model.RowKey;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * The reads behind message rendering. Each one covers a whole page, whatever conversations its messages are in, so a
 * page costs the same number of statements however many messages it holds. None of them locks.
 */
@Mapper
public interface MessageRenderMapper {
    /** The conversation's sequence bounds and the viewer's visible start; null when they are not a member. */
    Map<String, Object> selectWindow(@Param("conversationId") long conversationId, @Param("userId") long userId);

    /** The messages the viewer can see: a member from before the message who has not deleted it. */
    List<MessageDO> listVisible(@Param("viewer") long viewer, @Param("keys") Collection<RowKey> keys);

    /** Which of these messages the viewer deleted for themselves. */
    List<RowKey> listDeleted(@Param("viewer") long viewer, @Param("keys") Collection<RowKey> keys);

    List<MessageAttachmentDO> listAttachments(@Param("keys") Collection<RowKey> keys);

    List<MessageQuoteDO> listQuotes(@Param("keys") Collection<RowKey> keys);

    /** The sources the viewer may see quoted: live user messages they can see and have not deleted. */
    List<MessageDO> listQuotable(
            @Param("viewer") long viewer, @Param("keys") Collection<RowKey> keys, @Param("cutoff") Instant cutoff);

    List<MessageReactionDO> listReactions(@Param("keys") Collection<RowKey> keys);

    /**
     * The viewer's turns triggered by these messages or with these keys, as far as the viewer may see them: they
     * sent the trigger message as a person and can still see it.
     */
    List<AgentTurnDO> listTurnStates(
            @Param("viewer") long viewer,
            @Param("messages") Collection<RowKey> messages,
            @Param("turns") Collection<RowKey> turns,
            @Param("cutoff") Instant cutoff);

    /** The turns among these that still have retained thinking. */
    List<RowKey> listThinking(@Param("turns") Collection<RowKey> turns, @Param("since") Instant since);
}
