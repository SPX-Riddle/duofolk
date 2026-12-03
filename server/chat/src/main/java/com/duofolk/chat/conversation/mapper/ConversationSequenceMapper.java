package com.duofolk.chat.conversation.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

@Mapper
public interface ConversationSequenceMapper {
    /** The highest number a conversation has used. */
    record UsedSequence(long conversationId, long highest) {}

    /**
     * For each conversation that has messages or a row, its highest stored message or the row's {@code last_seq}
     * (left when retention deleted every message), whichever is higher. Conversations with neither are left out.
     */
    List<UsedSequence> highestUsed(@Param("conversationIds") Collection<Long> conversationIds);
}
