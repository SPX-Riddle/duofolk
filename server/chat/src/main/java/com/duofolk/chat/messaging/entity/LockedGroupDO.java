package com.duofolk.chat.messaging.entity;

import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.messaging.model.GroupStatus;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A conversation row locked for a membership change, with its group and its members: how many, and which of the
 * users the statement asked about. The group fields are null when the conversation is not a group.
 */
public class LockedGroupDO {
    private long conversationId;
    private ConversationKind kind;
    private GroupStatus status;
    private Long ownerId;
    private long memberCount;
    /** The asked-about users who are members, comma separated, or null. */
    private String present;

    public long getConversationId() {
        return conversationId;
    }

    public void setConversationId(long conversationId) {
        this.conversationId = conversationId;
    }

    public ConversationKind getKind() {
        return kind;
    }

    public void setKind(ConversationKind kind) {
        this.kind = kind;
    }

    public GroupStatus getStatus() {
        return status;
    }

    public void setStatus(GroupStatus status) {
        this.status = status;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(Long ownerId) {
        this.ownerId = ownerId;
    }

    public long getMemberCount() {
        return memberCount;
    }

    public void setMemberCount(long memberCount) {
        this.memberCount = memberCount;
    }

    public String getPresent() {
        return present;
    }

    public void setPresent(String present) {
        this.present = present;
    }

    /** The asked-about users who are members. */
    public Set<Long> members() {
        if (present == null || present.isEmpty()) {
            return Set.of();
        }
        return Arrays.stream(present.split(",")).map(Long::valueOf).collect(Collectors.toSet());
    }
}
