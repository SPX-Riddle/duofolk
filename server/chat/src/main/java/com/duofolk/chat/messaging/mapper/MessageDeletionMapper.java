package com.duofolk.chat.messaging.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.messaging.entity.MessageDeletionDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

@Mapper
public interface MessageDeletionMapper extends BaseMapper<MessageDeletionDO> {

    int insertIgnore(
            @Param("conversationId") long conversationId,
            @Param("userId") long userId,
            @Param("messageId") long messageId,
            @Param("deletedAt") Instant deletedAt);

    /** Deletes the message for this member if they can see it; 0 rows when they cannot or did already. */
    int insertVisible(
            @Param("conversationId") long conversationId,
            @Param("userId") long userId,
            @Param("messageId") long messageId,
            @Param("deletedAt") Instant deletedAt);

    long countDeletion(
            @Param("conversationId") long conversationId,
            @Param("userId") long userId,
            @Param("messageId") long messageId);

    List<Long> listUsers(@Param("conversationId") long conversationId, @Param("messageId") long messageId);

    List<MessageDeletionDO> listDeletions(
            @Param("conversationId") long conversationId,
            @Param("userIds") Collection<Long> userIds,
            @Param("messageIds") Collection<Long> messageIds);
}
