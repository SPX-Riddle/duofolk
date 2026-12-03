package com.duofolk.common.mq.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.common.mq.entity.BusinessTaskDO;
import com.duofolk.common.mq.entity.ClaimedTaskDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface BusinessTaskMapper extends BaseMapper<BusinessTaskDO> {
    int insertPending(
            @Param("taskId") String taskId,
            @Param("purpose") String purpose,
            @Param("targetKey") String targetKey,
            @Param("eventId") String eventId);

    int insertPendingAll(@Param("tasks") List<BusinessTaskDO> tasks);

    List<ClaimedTaskDO> lockDue(@Param("generation") long generation, @Param("limit") int limit);

    int claim(@Param("taskId") String taskId, @Param("token") String token, @Param("leaseMicros") long leaseMicros);

    int release(@Param("taskId") String taskId, @Param("token") String token, @Param("delayMicros") long delayMicros);

    int completeClaimed(@Param("taskId") String taskId, @Param("token") String token);

    int complete(@Param("taskId") String taskId);

    int deleteForEvent(@Param("eventId") String eventId);

    long countOpen();
}
