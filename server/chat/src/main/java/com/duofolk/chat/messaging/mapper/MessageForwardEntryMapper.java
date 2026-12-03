package com.duofolk.chat.messaging.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.messaging.entity.MessageForwardEntryDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

@Mapper
public interface MessageForwardEntryMapper extends BaseMapper<MessageForwardEntryDO> {

    int insertEntries(@Param("entries") List<MessageForwardEntryDO> entries);

    List<String> listSnapshots(
            @Param("conversationId") long conversationId,
            @Param("messageId") long messageId,
            @Param("start") int start,
            @Param("limit") int limit);

    /** Every entry of these forwarded records of one conversation, in order; one statement. */
    List<MessageForwardEntryDO> listAllOf(
            @Param("conversationId") long conversationId, @Param("messageIds") Collection<Long> messageIds);
}
