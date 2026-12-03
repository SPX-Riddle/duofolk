package com.duofolk.chat.delivery.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.delivery.entity.AgentContextDO;
import com.duofolk.chat.delivery.entity.TurnLockDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

@Mapper
public interface AgentContextMapper extends BaseMapper<AgentContextDO> {
    int insertInitial(@Param("conversationId") long conversationId, @Param("agentId") long agentId);

    int insertInitialAll(@Param("conversationId") long conversationId, @Param("agentIds") Collection<Long> agentIds);

    List<AgentContextDO> findAll(
            @Param("conversationId") long conversationId, @Param("agentIds") Collection<Long> agentIds);

    int raiseEpochs(@Param("conversationId") long conversationId, @Param("agentIds") Collection<Long> agentIds);

    AgentContextDO find(@Param("conversationId") long conversationId, @Param("agentId") long agentId);

    List<TurnLockDO> lockForTurns(@Param("id") long id, @Param("agentIds") Collection<Long> agentIds);

    TurnLockDO lockForSend(@Param("id") long id, @Param("agentId") long agentId);

    int setEpoch(
            @Param("conversationId") long conversationId, @Param("agentId") long agentId, @Param("epoch") long epoch);
}
