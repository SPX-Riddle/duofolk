package com.duofolk.chat.attachment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.attachment.entity.AttachmentUploadDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface AttachmentUploadMapper extends BaseMapper<AttachmentUploadDO> {
    AttachmentUploadDO find(@Param("conversationId") long conversationId, @Param("id") long id);

    AttachmentUploadDO findByRequest(
            @Param("conversationId") long conversationId,
            @Param("uploaderId") long uploaderId,
            @Param("requestId") String requestId);

    int renewCapability(
            @Param("conversationId") long conversationId,
            @Param("id") long id,
            @Param("capabilityHash") String capabilityHash);

    long countFullText(
            @Param("conversationId") long conversationId,
            @Param("uploaderId") long uploaderId,
            @Param("turnId") Long turnId);

    int insertUpload(@Param("upload") AttachmentUploadDO upload, @Param("intentHours") int intentHours);

    int startUpload(
            @Param("conversationId") long conversationId, @Param("id") long id, @Param("objectKey") String objectKey);

    int verify(@Param("conversationId") long conversationId, @Param("id") long id, @Param("objectId") long objectId);

    int failUploading(
            @Param("conversationId") long conversationId, @Param("id") long id, @Param("objectKey") String objectKey);

    int bind(@Param("conversationId") long conversationId, @Param("id") long id, @Param("messageId") long messageId);

    List<AttachmentUploadDO> listByIds(@Param("conversationId") long conversationId, @Param("ids") List<Long> ids);

    int bindAll(
            @Param("conversationId") long conversationId,
            @Param("ids") List<Long> ids,
            @Param("messageId") long messageId);

    int failStale();

    long countPendingForObject(@Param("conversationId") long conversationId, @Param("objectId") long objectId);

    List<AttachmentUploadDO> listExpired();

    int deleteExpired(@Param("conversationId") long conversationId, @Param("id") long id);
}
