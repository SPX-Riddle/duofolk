package com.duofolk.chat.messaging.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.messaging.entity.ChatWarningDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ChatWarningMapper extends BaseMapper<ChatWarningDO> {

    String selectDigest(@Param("operationId") String operationId);

    int insertIgnore(ChatWarningDO warning);

    String lockDigest(@Param("operationId") String operationId);

    String selectState(@Param("operationId") String operationId);
}
