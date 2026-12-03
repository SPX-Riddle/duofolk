package com.duofolk.user.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.account.entity.CleanupOperationRow;
import com.duofolk.user.agent.entity.AgentOperationDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;

@Mapper
public interface AgentOperationMapper extends BaseMapper<AgentOperationDO> {
    int insertOperations(@Param("operations") List<AgentOperationDO> operations);

    AgentOperationDO findByOperationId(String operationId);

    AgentOperationDO findByOwnerAndAgent(
            @Param("operationId") String operationId, @Param("ownerId") long ownerId, @Param("agentId") long agentId);

    Instant selectRequestCreatedAt(String operationId);

    /** Completes the operation, and the Agent's cleanup while the Agent is still at that deactivation. */
    int completeCleanup(
            @Param("operationId") String operationId,
            @Param("agentId") String agentId,
            @Param("version") String version);

    /** The event of a receipt chat may send: delivered to chat as this task, in this recovery generation. */
    CleanupOperationRow findReceiptEvent(
            @Param("taskId") String taskId, @Param("eventId") String eventId, @Param("generation") long generation);
}
