package com.duofolk.user.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.auth.entity.AuthMutationDO;
import com.duofolk.user.auth.model.AuthMutationState;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;

@Mapper
public interface AuthMutationMapper extends BaseMapper<AuthMutationDO> {
    int insertPrepared(AuthMutationDO mutation);

    List<AuthMutationDO> findRecoverable(@Param("cutoff") Instant cutoff);

    int markState(@Param("id") String id, @Param("state") AuthMutationState state);
}
