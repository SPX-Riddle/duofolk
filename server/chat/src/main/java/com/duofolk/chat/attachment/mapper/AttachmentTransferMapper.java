package com.duofolk.chat.attachment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.attachment.entity.AttachmentTransferDO;
import com.duofolk.chat.attachment.model.TransferState;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface AttachmentTransferMapper extends BaseMapper<AttachmentTransferDO> {
    int insertUploading(
            @Param("objectKey") String objectKey,
            @Param("conversationId") long conversationId,
            @Param("uploadId") long uploadId);

    int setState(@Param("objectKey") String objectKey, @Param("state") TransferState state);

    int orphanUploading(@Param("objectKey") String objectKey);

    int deleteBound(@Param("objectKey") String objectKey);

    List<AttachmentTransferDO> listForCleanup();

    int deleteOldOrphan(@Param("objectKey") String objectKey);
}
