package com.duofolk.chat.messaging.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.messaging.entity.ChatLifecycleGateDO;
import com.duofolk.chat.user.model.AccountStatus;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

@Mapper
public interface ChatLifecycleGateMapper extends BaseMapper<ChatLifecycleGateDO> {

    int ensure(@Param("userId") long userId);

    ChatLifecycleGateDO lock(@Param("userId") long userId);

    ChatLifecycleGateDO lockShared(@Param("userId") long userId);

    List<ChatLifecycleGateDO> listStatuses(@Param("userIds") Collection<Long> userIds);

    int updateStatus(
            @Param("userId") long userId,
            @Param("statusVersion") long statusVersion,
            @Param("status") AccountStatus status);
}
