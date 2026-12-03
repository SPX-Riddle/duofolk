package com.duofolk.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.admin.entity.AdminAccountDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface AdminAccountMapper extends BaseMapper<AdminAccountDO> {
    AdminAccountDO lockById(@Param("id") long id);

    List<AdminAccountDO> listAfter(@Param("after") long after, @Param("limit") int limit);

    int insertAccount(AdminAccountDO account);

    int bumpAuthVersion(@Param("id") long id, @Param("version") long version);
}
