package com.duofolk.user.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.account.entity.AccountAdminOperationDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface AccountAdminOperationMapper extends BaseMapper<AccountAdminOperationDO> {
    int insertReceipt(
            @Param("operationId") String operationId,
            @Param("subjectId") long subjectId,
            @Param("action") String action,
            @Param("digest") String digest);

    int updateResult(@Param("operationId") String operationId, @Param("resultJson") String resultJson);
}
