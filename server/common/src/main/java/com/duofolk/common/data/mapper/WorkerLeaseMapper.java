package com.duofolk.common.data.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.common.data.entity.WorkerLeaseDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;

@Mapper
public interface WorkerLeaseMapper extends BaseMapper<WorkerLeaseDO> {
    int ensure(@Param("workerId") int workerId, @Param("expired") Instant expired, @Param("now") Instant now);

    WorkerLeaseDO lock(@Param("workerId") int workerId);

    int assign(
            @Param("workerId") int workerId,
            @Param("ownerId") String ownerId,
            @Param("leaseUntil") Instant leaseUntil,
            @Param("now") Instant now);

    int renew(
            @Param("workerId") int workerId,
            @Param("ownerId") String ownerId,
            @Param("leaseUntil") Instant leaseUntil,
            @Param("now") Instant now);
}
