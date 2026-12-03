package com.duofolk.user.friend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.friend.entity.FriendDecisionRow;
import com.duofolk.user.friend.entity.FriendPairRow;
import com.duofolk.user.friend.entity.FriendRequestDO;
import com.duofolk.user.friend.model.FriendRequestStatus;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface FriendRequestMapper extends BaseMapper<FriendRequestDO> {
    FriendPairRow pairState(@Param("fromId") long fromId, @Param("toId") long toId, @Param("pair") String pair);

    FriendDecisionRow lockForDecision(long id);

    int acceptRaisingRelationVersions(long id);

    FriendRequestDO findById(long id);

    int insertRequest(FriendRequestDO request);

    int updateStatus(@Param("id") long id, @Param("status") FriendRequestStatus status);

    int expirePair(String pair);

    int deletePendingFrom(long userId);

    int deletePendingTo(long userId);

    List<FriendRequestDO> list(
            @Param("actor") long actor,
            @Param("box") String box,
            @Param("status") String status,
            @Param("before") long before,
            @Param("limit") int limit);

    int expireStale();

    int deleteStale();
}
