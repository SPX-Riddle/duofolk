package com.duofolk.chat.messaging.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.messaging.entity.MessageQuoteDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

@Mapper
public interface MessageQuoteMapper extends BaseMapper<MessageQuoteDO> {

    int insertQuotes(
            @Param("conversationId") long conversationId,
            @Param("messageId") long messageId,
            @Param("sourceIds") List<Long> sourceIds);

    List<Long> listSources(@Param("conversationId") long conversationId, @Param("messageId") long messageId);

    /** The quote rows of these messages of one conversation, each message's in quote order. */
    List<MessageQuoteDO> listSourcesOf(
            @Param("conversationId") long conversationId, @Param("messageIds") Collection<Long> messageIds);

    List<Long> listQuotedMessages(
            @Param("conversationId") long conversationId, @Param("sourceMessageId") long sourceMessageId);
}
