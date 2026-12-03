package com.duofolk.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.admin.entity.AdminAccountLockDO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AdminAccountLockMapper extends BaseMapper<AdminAccountLockDO> {
    Integer lockSingleton();
}
