package com.duofolk.chat.messaging.entity;

/** The newest message one member can see in a conversation, for their summary. */
public class LatestMessageDO extends MessageDO {
    private long viewerId;

    public long getViewerId() {
        return viewerId;
    }

    public void setViewerId(long viewerId) {
        this.viewerId = viewerId;
    }
}
