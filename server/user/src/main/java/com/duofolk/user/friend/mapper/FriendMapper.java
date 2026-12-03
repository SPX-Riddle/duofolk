package com.duofolk.user.friend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.friend.entity.FriendDO;
import com.duofolk.user.friend.entity.FriendDirectoryRow;
import com.duofolk.user.friend.entity.FriendPeerRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

@Mapper
public interface FriendMapper extends BaseMapper<FriendDO> {
    /** The rows among these (user, friend) pairs that exist; a pair is {@code userId} and {@code friendId}. */
    List<FriendDO> listPairs(@Param("pairs") List<Map<String, Long>> pairs);

    int insertBoth(
            @Param("a") long a,
            @Param("b") long b,
            @Param("aRemark") String aRemark,
            @Param("bRemark") String bRemark,
            @Param("automatic") boolean automatic);

    /** {@code user} and each of {@code peers} become automatic friends in both directions. */
    int insertAutomatic(@Param("user") long user, @Param("peers") List<Long> peers);

    int deleteOne(@Param("userId") long userId, @Param("friendId") long friendId);

    /** Deletes these rows by primary key; a row is {@code userId} and {@code friendId}. */
    int deleteRows(@Param("rows") List<FriendDO> rows);

    long count(@Param("userId") long userId, @Param("friendId") long friendId);

    /**
     * Every row naming the user on either side, without locks; removal is one-way, so a user can be listed by
     * someone it does not list.
     */
    List<FriendDO> listRowsOf(@Param("userId") long userId);

    /** Every friend row of these users, plus one row per user with no friends; one statement. */
    List<FriendDirectoryRow> directory(@Param("ids") List<Long> ids);

    /** Each of these users, plus its friend rows among {@code friendIds}; one row per user without any. */
    List<FriendDirectoryRow> edges(@Param("ids") List<Long> ids, @Param("friendIds") List<Long> friendIds);

    List<FriendPeerRow> listPeers(@Param("userId") long userId, @Param("after") long after, @Param("limit") int limit);

    int updateRemark(@Param("userId") long userId, @Param("friendId") long friendId, @Param("remark") String remark);
}
