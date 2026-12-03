package com.duofolk.user.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.account.entity.AdminUserRow;
import com.duofolk.user.account.entity.UserAccountRow;
import com.duofolk.user.account.entity.UserDO;
import com.duofolk.user.account.entity.UserProfileRow;
import com.duofolk.user.account.model.AccountStatus;
import com.duofolk.user.account.model.UserType;
import com.duofolk.user.friend.entity.RelationVersionRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface UserMapper extends BaseMapper<UserDO> {
    UserDO lockById(long id);

    UserDO lockHumanById(long id);

    AccountStatus lockStatus(long id);

    List<AccountStatus> lockStatuses(@Param("ids") List<Long> ids);

    long countOwnedActiveAgent(@Param("agentId") long agentId, @Param("ownerId") long ownerId);

    List<RelationVersionRow> relationVersions(@Param("ids") List<Long> ids);

    List<RelationVersionRow> lockRelationVersions(@Param("ids") List<Long> ids);

    List<Long> listIdsAfter(@Param("after") long after, @Param("limit") int limit);

    List<Long> lockIds(@Param("ids") List<Long> ids);

    UserAccountRow accountById(long id);

    UserAccountRow lockAccountById(long id);

    UserAccountRow lockAccountByEmail(String email);

    UserAccountRow accountByEmail(String email);

    UserProfileRow profile(@Param("id") long id, @Param("activeOnly") boolean activeOnly);

    List<UserProfileRow> profiles(@Param("ids") List<Long> ids);

    /** The status and profile versions of these users, which version their cached profiles. */
    List<UserProfileRow> cacheVersions(@Param("ids") List<Long> ids);

    List<AdminUserRow> adminUsers(
            @Param("after") long after,
            @Param("query") String query,
            @Param("queryId") Long queryId,
            @Param("type") UserType type,
            @Param("status") AccountStatus status,
            @Param("limit") int limit);

    AdminUserRow adminUser(long id);

    List<AdminUserRow> adminUsersByIds(@Param("ids") List<Long> ids);

    List<AdminUserRow> adminAgents(
            @Param("ownerId") long ownerId, @Param("after") long after, @Param("limit") int limit);

    int insertHumanUser(UserDO user);

    int insertAgentUser(UserDO user);

    int updateProfile(
            @Param("id") long id,
            @Param("nickname") String nickname,
            @Param("bio") String bio,
            @Param("language") String language);

    int updateAvatar(@Param("id") long id, @Param("key") String key);

    UserProfileRow lockProfile(long id);

    String selectAvatarKey(long id);

    int updateStatusConditional(
            @Param("id") long id,
            @Param("status") AccountStatus status,
            @Param("banned") boolean banned,
            @Param("reason") String reason);

    int updateStatusForAgent(
            @Param("id") long id,
            @Param("status") AccountStatus status,
            @Param("version") long version,
            @Param("banned") boolean banned,
            @Param("reason") String reason);

    int updateStatusForAgents(
            @Param("ids") List<Long> ids,
            @Param("status") AccountStatus status,
            @Param("banned") boolean banned,
            @Param("reason") String reason);

    int deactivateAgentUsers(@Param("ids") List<Long> ids);

    int updateAgentLimit(@Param("id") long id, @Param("limit") Integer limit);

    long selectStatusVersion(long id);

    int incrementRelationVersion(@Param("ids") List<Long> ids);

    long selectRelationVersion(long id);

    int deactivateHuman(long id);

    int activateAgentUser(@Param("id") long id, @Param("version") long version);

    int updateTypeAndStatus(@Param("id") long id, @Param("type") UserType type, @Param("status") AccountStatus status);
}
