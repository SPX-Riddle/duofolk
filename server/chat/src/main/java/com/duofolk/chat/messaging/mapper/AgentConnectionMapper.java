package com.duofolk.chat.messaging.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.messaging.entity.AgentConnectionDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface AgentConnectionMapper extends BaseMapper<AgentConnectionDO> {

    String selectConnectorVersion(@Param("agentId") long agentId);

    /** The Agent's current connection and when it opened, or null. */
    AgentConnectionDO selectCurrent(@Param("agentId") long agentId);

    /** Makes this the Agent's connection unless a newer one already is; see the statement. */
    int upsert(AgentConnectionDO connection);

    long countConnection(@Param("agentId") long agentId, @Param("connectionId") String connectionId);

    int deleteConnection(@Param("agentId") long agentId, @Param("connectionId") String connectionId);
}
