package com.duofolk.chat.delivery.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.delivery.entity.TurnMemberFenceDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TurnMemberFenceMapper extends BaseMapper<TurnMemberFenceDO> {
    long countFenced(
            @Param("conversationId") long conversationId,
            @Param("seq") long seq,
            @Param("userId") long userId,
            @Param("membershipId") long membershipId,
            @Param("senderId") Long senderId,
            @Param("senderMembershipId") Long senderMembershipId);

    int raise(
            @Param("conversationId") long conversationId,
            @Param("userId") long userId,
            @Param("membershipId") long membershipId,
            @Param("throughSeq") long throughSeq);
}
