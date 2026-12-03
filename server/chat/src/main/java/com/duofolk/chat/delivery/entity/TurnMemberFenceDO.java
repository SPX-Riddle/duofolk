package com.duofolk.chat.delivery.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("turn_member_fence")
public class TurnMemberFenceDO {
    @TableField("conversation_id")
    private long conversationId;

    @TableField("user_id")
    private long userId;

    @TableField("membership_id")
    private long membershipId;

    @TableField("through_seq")
    private long throughSeq;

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

    public long getThroughSeq() {
        return throughSeq;
    }

    public void setThroughSeq(long throughSeq) {
        this.throughSeq = throughSeq;
    }
}
