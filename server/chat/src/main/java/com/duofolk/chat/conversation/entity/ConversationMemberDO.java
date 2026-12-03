package com.duofolk.chat.conversation.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.chat.conversation.model.MemberRole;
import com.duofolk.chat.user.model.UserType;

import java.time.Instant;

@TableName("conversation_member")
public class ConversationMemberDO {
    @TableField("conversation_id")
    private long conversationId;

    @TableField("user_id")
    private long userId;

    @TableField("membership_id")
    private long membershipId;

    @TableField("role")
    private MemberRole role;

    @TableField("visible_from_seq")
    private long visibleFromSeq;

    @TableField("read_seq")
    private long readSeq;

    @TableField("hidden_at_seq")
    private Long hiddenAtSeq;

    @TableField("joined_at")
    private Instant joinedAt;

    @TableField("user_type")
    private UserType userType;

    @TableField("owner_id")
    private Long ownerId;

    @TableField("last_mention_seq")
    private long lastMentionSeq;

    public long getConversationId() {
        return conversationId;
    }

    public void setConversationId(long conversationId) {
        this.conversationId = conversationId;
    }

    public long getUserId() {
        return userId;
    }

    public void setUserId(long userId) {
        this.userId = userId;
    }

    public long getMembershipId() {
        return membershipId;
    }

    public void setMembershipId(long membershipId) {
        this.membershipId = membershipId;
    }

    public MemberRole getRole() {
        return role;
    }

    public void setRole(MemberRole role) {
        this.role = role;
    }

    public long getVisibleFromSeq() {
        return visibleFromSeq;
    }

    public void setVisibleFromSeq(long visibleFromSeq) {
        this.visibleFromSeq = visibleFromSeq;
    }

    public long getReadSeq() {
        return readSeq;
    }

    public void setReadSeq(long readSeq) {
        this.readSeq = readSeq;
    }

    public Long getHiddenAtSeq() {
        return hiddenAtSeq;
    }

    public void setHiddenAtSeq(Long hiddenAtSeq) {
        this.hiddenAtSeq = hiddenAtSeq;
    }

    public Instant getJoinedAt() {
        return joinedAt;
    }

    public void setJoinedAt(Instant joinedAt) {
        this.joinedAt = joinedAt;
    }

    public UserType getUserType() {
        return userType;
    }

    public void setUserType(UserType userType) {
        this.userType = userType;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(Long ownerId) {
        this.ownerId = ownerId;
    }

    public long getLastMentionSeq() {
        return lastMentionSeq;
    }

    public void setLastMentionSeq(long lastMentionSeq) {
        this.lastMentionSeq = lastMentionSeq;
    }
}
