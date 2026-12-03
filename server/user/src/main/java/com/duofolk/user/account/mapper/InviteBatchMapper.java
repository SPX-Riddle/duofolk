package com.duofolk.user.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.account.entity.InviteBatchDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface InviteBatchMapper extends BaseMapper<InviteBatchDO> {
    int insertOnDuplicate(
            @Param("batchId") String batchId, @Param("requestedCount") int requestedCount, @Param("note") String note);

    InviteBatchDO lockById(String batchId);

    long countById(String batchId);
}
