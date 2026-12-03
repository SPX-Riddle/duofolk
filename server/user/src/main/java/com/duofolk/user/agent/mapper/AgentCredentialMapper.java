package com.duofolk.user.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.agent.entity.AgentCredentialDO;
import com.duofolk.user.auth.entity.CredentialSubjectRow;
import com.duofolk.user.auth.entity.CredentialVersionRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface AgentCredentialMapper extends BaseMapper<AgentCredentialDO> {
    int insertCredential(
            @Param("agentId") long agentId, @Param("plaintext") byte[] plaintext, @Param("digest") String digest);

    String selectPlaintext(long agentId);

    CredentialSubjectRow authenticate(String digest);

    List<CredentialVersionRow> cacheVersions(
            @Param("agentIds") List<Long> agentIds, @Param("ownerIds") List<Long> ownerIds);
}
