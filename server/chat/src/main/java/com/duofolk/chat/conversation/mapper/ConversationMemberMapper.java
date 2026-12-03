package com.duofolk.chat.conversation.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

@Mapper
public interface ConversationMemberMapper extends BaseMapper<ConversationMemberDO> {
    int insertRows(@Param("rows") List<ConversationMemberDO> rows);

    List<ConversationMemberDO> listForUser(
            @Param("userId") long userId, @Param("conversationIds") Collection<Long> conversationIds);

    int clearView(
            @Param("conversationId") long conversationId,
            @Param("userId") long userId,
            @Param("visibleFromSeq") long visibleFromSeq,
            @Param("readSeq") long readSeq,
            @Param("hiddenAtSeq") long hiddenAtSeq);

    ConversationMemberDO selectMember(@Param("conversationId") long conversationId, @Param("userId") long userId);

    long countMembers(@Param("conversationId") long conversationId);

    List<ConversationMemberDO> listMembers(@Param("conversationId") long conversationId);

    List<ConversationMemberDO> listVisibleMembers(@Param("conversationId") long conversationId, @Param("seq") long seq);

    Long firstHuman(@Param("conversationId") long conversationId);

    List<Long> listMemberIds(@Param("conversationId") long conversationId);

    /** The Agents of a group other than {@code except}, longest members first, at most {@code limit}. */
    List<Long> listOtherAgentIds(
            @Param("conversationId") long conversationId, @Param("except") long except, @Param("limit") int limit);

    /** Advances a member's read position to {@code seq}, at most the highest number used; 0 rows when it would not. */
    int raiseRead(@Param("conversationId") long conversationId, @Param("userId") long userId, @Param("seq") long seq);

    int hide(@Param("conversationId") long conversationId, @Param("userId") long userId, @Param("seq") long seq);

    int setOwnerRole(@Param("conversationId") long conversationId, @Param("userId") long userId);

    int deleteMember(@Param("conversationId") long conversationId, @Param("userId") long userId);

    /** Inserts the members chat has not seen deactivated or banned and returns how many it inserted. */
    int insertAdmitted(
            @Param("conversationId") long conversationId, @Param("members") List<ConversationMemberDO> members);

    long countMembership(
            @Param("conversationId") long conversationId,
            @Param("userId") long userId,
            @Param("membershipId") long membershipId);

    long countMembershipVisibleAt(
            @Param("conversationId") long conversationId,
            @Param("userId") long userId,
            @Param("membershipId") long membershipId,
            @Param("seq") long seq);
}
