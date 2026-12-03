package com.duofolk.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.admin.entity.AuthMutationDO;
import com.duofolk.admin.model.AuthMutationState;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;

@Mapper
public interface AuthMutationMapper extends BaseMapper<AuthMutationDO> {
    int insertPrepared(AuthMutationDO mutation);

    int markState(@Param("id") String id, @Param("state") AuthMutationState state);

    List<String> findRecoverable(@Param("cutoff") Instant cutoff);

    int deleteTerminalBefore(@Param("cutoff") Instant cutoff);
}
