package com.duofolk.user.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.agent.entity.OnboardingCodeDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;

@Mapper
public interface OnboardingCodeMapper extends BaseMapper<OnboardingCodeDO> {
    Long selectOwnerIdByDigest(String digest);

    OnboardingCodeDO lockByDigest(String digest);

    int insertIssue(
            @Param("ownerId") long ownerId,
            @Param("operationId") String operationId,
            @Param("digest") String digest,
            @Param("expiresAt") Instant expiresAt);

    int insertReconnect(
            @Param("ownerId") long ownerId,
            @Param("agentId") long agentId,
            @Param("operationId") String operationId,
            @Param("digest") String digest,
            @Param("expiresAt") Instant expiresAt);

    int revokeByAgent(long agentId);

    int revokeByOwner(long ownerId);

    int revokeUnusedByOwner(long ownerId);

    int markUsed(
            @Param("digest") String digest,
            @Param("agentId") long agentId,
            @Param("installId") String installId,
            @Param("version") String version,
            @Param("os") String os,
            @Param("arch") String arch);

    OnboardingCodeDO findByOwnerAndOperation(@Param("ownerId") long ownerId, @Param("operationId") String operationId);
}
