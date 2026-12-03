package com.duofolk.chat.messaging.entity;

import java.util.Arrays;
import java.util.List;

/**
 * A message locked for its recall, with what the recall decides on: where the recalling member and the sender see
 * the conversation from (null when not a member), the sender's owner when an Agent sent it, and the messages that
 * quote it.
 */
public class RecallTargetDO extends MessageDO {
    private Long actorVisibleFrom;
    private Long senderVisibleFrom;
    private Long senderOwnerId;
    private String quotingIds;

    public Long getActorVisibleFrom() {
        return actorVisibleFrom;
    }

    public void setActorVisibleFrom(Long actorVisibleFrom) {
        this.actorVisibleFrom = actorVisibleFrom;
    }

    public Long getSenderVisibleFrom() {
        return senderVisibleFrom;
    }

    public void setSenderVisibleFrom(Long senderVisibleFrom) {
        this.senderVisibleFrom = senderVisibleFrom;
    }

    public Long getSenderOwnerId() {
        return senderOwnerId;
    }

    public void setSenderOwnerId(Long senderOwnerId) {
        this.senderOwnerId = senderOwnerId;
    }

    public String getQuotingIds() {
        return quotingIds;
    }

    public void setQuotingIds(String quotingIds) {
        this.quotingIds = quotingIds;
    }

    /** The messages that quote this one. */
    public List<Long> quoting() {
        return quotingIds == null || quotingIds.isEmpty()
                ? List.of()
                : Arrays.stream(quotingIds.split(",")).map(Long::valueOf).toList();
    }
}
