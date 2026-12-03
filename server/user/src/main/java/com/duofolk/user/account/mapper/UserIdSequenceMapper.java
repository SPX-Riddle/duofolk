package com.duofolk.user.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.account.entity.UserIdSequenceDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UserIdSequenceMapper extends BaseMapper<UserIdSequenceDO> {
    int advance(@Param("step") int step);

    long selectValue();
}
