package com.duofolk.chat.messaging.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.attachment.entity.StoredAttachmentDO;
import com.duofolk.chat.messaging.entity.MessageAttachmentDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface MessageAttachmentMapper extends BaseMapper<MessageAttachmentDO> {

    int recall(@Param("conversationId") long conversationId, @Param("messageId") long messageId);

    int insertBound(@Param("attachment") MessageAttachmentDO attachment, @Param("retentionDays") int retentionDays);

    int insertForwarded(MessageAttachmentDO attachment);

    int insertBoundAll(
            @Param("attachments") List<MessageAttachmentDO> attachments, @Param("retentionDays") int retentionDays);

    int insertForwardedAll(@Param("attachments") List<MessageAttachmentDO> attachments);

    /** The references of several messages of one conversation, in ID order. */
    List<MessageAttachmentDO> listByMessages(
            @Param("conversationId") long conversationId, @Param("messageIds") List<Long> messageIds);

    List<MessageAttachmentDO> listByMessage(
            @Param("conversationId") long conversationId, @Param("messageId") long messageId);

    long countByMessage(@Param("conversationId") long conversationId, @Param("messageId") long messageId);

    Long selectRefreshableMessage(
            @Param("conversationId") long conversationId,
            @Param("id") long id,
            @Param("visibleFromSeq") long visibleFromSeq,
            @Param("retentionYears") int retentionYears,
            @Param("viewer") long viewer);

    StoredAttachmentDO selectDownload(@Param("conversationId") long conversationId, @Param("id") long id);

    long countLiveForObject(@Param("conversationId") long conversationId, @Param("objectId") long objectId);

    int expireDue();
}
