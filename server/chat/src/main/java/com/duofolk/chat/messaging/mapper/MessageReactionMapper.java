package com.duofolk.chat.messaging.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.messaging.entity.MessageReactionDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@Mapper
public interface MessageReactionMapper extends BaseMapper<MessageReactionDO> {

    int insertIgnore(
            @Param("conversationId") long conversationId,
            @Param("messageId") long messageId,
            @Param("userId") long userId,
            @Param("emoji") String emoji);

    int deleteReaction(
            @Param("conversationId") long conversationId,
            @Param("messageId") long messageId,
            @Param("userId") long userId,
            @Param("emoji") String emoji);

    /**
     * Adds the member's reaction when they may react: a normal message they see, in a direct conversation of
     * friends or an active group. 0 rows when they may not or it is there already.
     */
    int insertIfAllowed(
            @Param("conversationId") long conversationId,
            @Param("messageId") long messageId,
            @Param("userId") long userId,
            @Param("emoji") String emoji,
            @Param("cutoff") Instant cutoff);

    /** Removes the member's reaction under the conditions of {@link #insertIfAllowed}. */
    int deleteIfAllowed(
            @Param("conversationId") long conversationId,
            @Param("messageId") long messageId,
            @Param("userId") long userId,
            @Param("emoji") String emoji,
            @Param("cutoff") Instant cutoff);

    /**
     * The conversation's {@code kind}, {@code relationshipActive} and {@code groupStatus}, and whether the member may
     * react to the message ({@code reactable}); null when the conversation does not exist.
     */
    Map<String, Object> selectReactionCheck(
            @Param("conversationId") long conversationId,
            @Param("messageId") long messageId,
            @Param("userId") long userId,
            @Param("cutoff") Instant cutoff);

    List<MessageReactionDO> listByMessage(
            @Param("conversationId") long conversationId, @Param("messageId") long messageId);
}
