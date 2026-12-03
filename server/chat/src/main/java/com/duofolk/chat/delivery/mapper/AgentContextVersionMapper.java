package com.duofolk.chat.delivery.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.delivery.entity.AgentContextDO;
import com.duofolk.chat.delivery.entity.AgentContextVersionDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

@Mapper
public interface AgentContextVersionMapper extends BaseMapper<AgentContextVersionDO> {
    int insertFirstIgnore(
            @Param("conversationId") long conversationId,
            @Param("agentId") long agentId,
            @Param("contextKey") String contextKey,
            @Param("now") Instant now);

    /** Each version's {@code agentId} and {@code contextKey} are used. */
    int insertFirstIgnoreAll(
            @Param("conversationId") long conversationId,
            @Param("versions") List<AgentContextVersionDO> versions,
            @Param("now") Instant now);

    AgentContextVersionDO find(
            @Param("conversationId") long conversationId, @Param("agentId") long agentId, @Param("epoch") long epoch);

    int raiseContextSeq(
            @Param("conversationId") long conversationId,
            @Param("agentId") long agentId,
            @Param("epoch") long epoch,
            @Param("seq") long seq);

    int close(
            @Param("conversationId") long conversationId,
            @Param("agentId") long agentId,
            @Param("epoch") long epoch,
            @Param("toSeq") long toSeq);

    int closeAll(
            @Param("conversationId") long conversationId,
            @Param("contexts") Collection<AgentContextDO> contexts,
            @Param("toSeq") long toSeq);

    int insertVersions(@Param("versions") List<AgentContextVersionDO> versions);

    int insertVersion(AgentContextVersionDO version);
}
