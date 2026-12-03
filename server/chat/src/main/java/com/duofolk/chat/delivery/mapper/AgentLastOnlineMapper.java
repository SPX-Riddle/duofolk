package com.duofolk.chat.delivery.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.delivery.entity.AgentLastOnlineDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

@Mapper
public interface AgentLastOnlineMapper extends BaseMapper<AgentLastOnlineDO> {
    /** The rows of these Agents that have one; one statement. */
    List<AgentLastOnlineDO> selectAll(@Param("agentIds") Collection<Long> agentIds);

    int touch(@Param("agentId") long agentId);
}
