package com.duofolk.user.search.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.search.entity.UserSearchStateDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UserSearchStateMapper extends BaseMapper<UserSearchStateDO> {
    UserSearchStateDO findSingleton();

    int reset(@Param("indexName") String indexName);

    int setScan(@Param("scanId") long scanId);

    int setReady(@Param("scanId") long scanId);

    int disable();
}
