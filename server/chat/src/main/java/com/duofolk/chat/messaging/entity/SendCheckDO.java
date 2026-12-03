package com.duofolk.chat.messaging.entity;

import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.messaging.model.GroupStatus;

import java.time.Instant;

/**
 * Why a conditional message insert wrote nothing, read only after it did: the conversation (a null kind when it does
 * not exist), whether the sender is a member, whether the peer of a direct conversation is deactivated, how many of
 * the mentioned users are, and the message an earlier attempt of the same request stored, if any.
 */
public class SendCheckDO {
    private ConversationKind kind;
    private boolean relationshipActive;
    private GroupStatus groupStatus;
    private boolean member;
    private boolean peerDeactivated;
    private long mentionedMembers;
    private Long retainedId;
    private Long retainedSeq;
    private Instant retainedSentAt;
    private String retainedDigest;

    public ConversationKind getKind() {
        return kind;
    }

    public void setKind(ConversationKind kind) {
        this.kind = kind;
    }

    public boolean isRelationshipActive() {
        return relationshipActive;
    }

    public void setRelationshipActive(boolean relationshipActive) {
        this.relationshipActive = relationshipActive;
    }

    public GroupStatus getGroupStatus() {
        return groupStatus;
    }

    public void setGroupStatus(GroupStatus groupStatus) {
        this.groupStatus = groupStatus;
    }

    public boolean isMember() {
        return member;
    }

    public void setMember(boolean member) {
        this.member = member;
    }

    public boolean isPeerDeactivated() {
        return peerDeactivated;
    }

    public void setPeerDeactivated(boolean peerDeactivated) {
        this.peerDeactivated = peerDeactivated;
    }

    public long getMentionedMembers() {
        return mentionedMembers;
    }

    public void setMentionedMembers(long mentionedMembers) {
        this.mentionedMembers = mentionedMembers;
    }

    public Long getRetainedId() {
        return retainedId;
    }

    public void setRetainedId(Long retainedId) {
        this.retainedId = retainedId;
    }

    public Long getRetainedSeq() {
        return retainedSeq;
    }

    public void setRetainedSeq(Long retainedSeq) {
        this.retainedSeq = retainedSeq;
    }

    public Instant getRetainedSentAt() {
        return retainedSentAt;
    }

    public void setRetainedSentAt(Instant retainedSentAt) {
        this.retainedSentAt = retainedSentAt;
    }

    public String getRetainedDigest() {
        return retainedDigest;
    }

    public void setRetainedDigest(String retainedDigest) {
        this.retainedDigest = retainedDigest;
    }
}
