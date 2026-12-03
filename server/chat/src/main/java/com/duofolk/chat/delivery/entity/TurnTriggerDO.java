package com.duofolk.chat.delivery.entity;

import com.duofolk.chat.messaging.entity.MessageDO;

/** A turn's trigger message, if it still exists, and its sender's membership, if it is still current. */
public class TurnTriggerDO {
    private MessageDO message;
    private Long senderMembershipId;

    public MessageDO getMessage() {
        return message;
    }

    public void setMessage(MessageDO message) {
        this.message = message;
    }

    public Long getSenderMembershipId() {
        return senderMembershipId;
    }

    public void setSenderMembershipId(Long senderMembershipId) {
        this.senderMembershipId = senderMembershipId;
    }
}
