package com.duofolk.chat.search.mapper;

import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.messaging.entity.MessageAttachmentDO;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.entity.MessageIndexTaskDO;
import com.duofolk.chat.messaging.model.RowKey;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

/** What one page of index tasks reads and writes, each with one statement however many tasks the page holds. */
@Mapper
public interface MessageSearchSyncMapper {
    List<MessageDO> listMessages(@Param("keys") Collection<RowKey> keys);

    /** The attachment names of these messages: conversation, message and name. */
    List<MessageAttachmentDO> listAttachmentNames(@Param("keys") Collection<RowKey> keys);

    /** The members of these conversations with where each sees them from: conversation, user and start. */
    List<ConversationMemberDO> listViewers(@Param("conversationIds") Collection<Long> conversationIds);

    /** Completes the tasks up to the version each was written at; a newer version queued meanwhile stays pending. */
    int completeAll(@Param("tasks") Collection<MessageIndexTaskDO> tasks);

    int retryAll(@Param("keys") Collection<RowKey> keys);
}
