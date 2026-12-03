package com.duofolk.user.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.account.entity.UserManagementReceiptDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UserManagementReceiptMapper extends BaseMapper<UserManagementReceiptDO> {
    int insertOnDuplicate(
            @Param("operationId") String operationId, @Param("action") String action, @Param("digest") String digest);

    UserManagementReceiptDO lockById(String operationId);

    int updateResult(@Param("operationId") String operationId, @Param("resultJson") String resultJson);
}
