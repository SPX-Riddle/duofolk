package com.duofolk.user.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.agent.entity.AgentDO;
import com.duofolk.user.agent.entity.AgentPeerRow;
import com.duofolk.user.agent.entity.AgentSummaryRow;
import com.duofolk.user.agent.entity.AgentViewRow;
import com.duofolk.user.agent.model.AgentStatus;
import com.duofolk.user.agent.model.BanSource;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface AgentMapper extends BaseMapper<AgentDO> {
    Long selectOwnerId(long id);

    AgentDO lockById(long id);

    /** Every Agent of the owner under its row lock, in ID order; the owner's and the Agents' user rows come first. */
    List<AgentDO> lockByOwner(long ownerId);

    AgentDO lockOwnedById(@Param("id") long id, @Param("ownerId") long ownerId);

    /** One Agent of {@link #deactivateAll}: its new status version and its cleanup operation. */
    record Deactivation(long id, long version, String operationId) {}

    int deactivateAll(@Param("agents") List<Deactivation> agents);

    int updateStatus(@Param("id") long id, @Param("status") AgentStatus status, @Param("source") BanSource source);

    int updateStatuses(
            @Param("ids") List<Long> ids, @Param("status") AgentStatus status, @Param("source") BanSource source);

    int updateBanSource(@Param("id") long id, @Param("source") BanSource source);

    long selectStatusVersion(long id);

    int insertAgent(AgentDO agent);

    long countActiveByOwner(long ownerId);

    List<Long> listIdsByOwner(long ownerId);

    /** The owner's Agents with their user rows locked; call with the owner locked. */
    List<AgentPeerRow> lockPeersOfOwner(long ownerId);

    List<AgentViewRow> viewsByOwner(long ownerId);

    AgentViewRow viewById(long id);

    /** At most 500 summaries; an ID that is not an Agent is absent. */
    List<AgentSummaryRow> summaries(@Param("ids") List<Long> ids);

    /** Each Agent's status version and the profile version of its user row; a non-Agent is absent. */
    List<AgentSummaryRow> summaryVersions(@Param("ids") List<Long> ids);

    int restore(@Param("id") long id, @Param("version") long version, @Param("runtimeKind") String runtimeKind);

    List<AgentDO> lockActiveByOwner(long ownerId);

    List<AgentDO> lockBannedOwnerSourcedByOwner(long ownerId);

    long countOwnerRelationship(@Param("a") long a, @Param("b") long b);
}
