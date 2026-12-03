package com.duofolk.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.admin.entity.AdminOperationDO;
import com.duofolk.admin.model.AdminOperationState;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;

@Mapper
public interface AdminOperationMapper extends BaseMapper<AdminOperationDO> {
    int insertPendingOnDuplicate(AdminOperationDO operation);

    int insertAudit(
            @Param("operationId") String operationId,
            @Param("operatorId") long operatorId,
            @Param("action") String action,
            @Param("targetId") long targetId);

    AdminOperationDO findWithTargetService(@Param("id") String id);

    List<AdminOperationDO> findPendingWithTargetService();

    int markFailedIfPending(@Param("id") String id, @Param("errorCode") Integer errorCode);

    int touchIfPending(@Param("id") String id);

    int completeIfPending(
            @Param("id") String id, @Param("state") AdminOperationState state, @Param("errorCode") Integer errorCode);

    int markPending(@Param("id") String id);

    int markCompleted(@Param("id") String id);

    int deleteTerminalBefore(@Param("cutoff") Instant cutoff);
}
