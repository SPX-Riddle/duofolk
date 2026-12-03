package com.duofolk.chat.attachment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.attachment.entity.AttachmentObjectDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface AttachmentObjectMapper extends BaseMapper<AttachmentObjectDO> {
    int insertObject(AttachmentObjectDO object);

    AttachmentObjectDO lock(@Param("conversationId") long conversationId, @Param("id") long id);

    long countAvailable(@Param("conversationId") long conversationId, @Param("id") long id);

    /** The objects of one conversation, locked in ID order. */
    List<AttachmentObjectDO> lockAll(@Param("conversationId") long conversationId, @Param("ids") List<Long> ids);

    /** Which of these objects, as {@code conversationId} and {@code id} of each key, are available. */
    List<AttachmentObjectDO> listAvailable(@Param("keys") List<AttachmentObjectDO> keys);

    List<AttachmentObjectDO> listCollectable();

    int markDeleting(@Param("conversationId") long conversationId, @Param("id") long id);

    int deleteDeleting(@Param("conversationId") long conversationId, @Param("id") long id);

    long countByKey(@Param("objectKey") String objectKey);
}
