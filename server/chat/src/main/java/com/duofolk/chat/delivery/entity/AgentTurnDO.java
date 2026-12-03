package com.duofolk.chat.delivery.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.chat.delivery.model.TurnState;
import com.duofolk.chat.user.model.UserType;

import java.time.Instant;

/** One Agent turn. The conversation owns it; at most one per Agent and conversation is in flight. */
@TableName("agent_turn")
public class AgentTurnDO {
    @TableField("conversation_id")
    private long conversationId;

    @TableField("turn_id")
    private long turnId;

    @TableField("trigger_message_id")
    private long triggerMessageId;

    @TableField("trigger_seq")
    private long triggerSeq;

    @TableField("agent_id")
    private long agentId;

    @TableField("membership_id")
    private long membershipId;

    @TableField("context_epoch")
    private long contextEpoch;

    @TableField("context_from_seq")
    private long contextFromSeq;

    @TableField("context_to_seq")
    private long contextToSeq;

    @TableField("prompt_version")
    private String promptVersion;

    @TableField("state")
    private TurnState state;

    @TableField("state_version")
    private long stateVersion;

    @TableField("trigger_sent_at")
    private Instant triggerSentAt;

    @TableField("received_at")
    private Instant receivedAt;

    @TableField("result_digest")
    private String resultDigest;

    @TableField("reply_message_id")
    private Long replyMessageId;

    @TableField("error")
    private String error;

    @TableField("model")
    private String model;

    @TableField("cancel_reason")
    private String cancelReason;

    @TableField("resolved_at")
    private Instant resolvedAt;

    @TableField("trigger_sender_id")
    private Long triggerSenderId;

    @TableField("trigger_sender_type")
    private UserType triggerSenderType;

    @TableField("trigger_membership_id")
    private Long triggerMembershipId;

    @TableField("owner_id")
    private Long ownerId;

    @TableField("recovery_generation")
    private long recoveryGeneration;

    @TableField("sent_at")
    private Instant sentAt;

    @TableField("sent_connection_id")
    private String sentConnectionId;

    @TableField("in_flight")
    private boolean inFlight;

    @TableField("created_at")
    private Instant createdAt;

    @TableField("updated_at")
    private Instant updatedAt;

    public long getConversationId() {
        return conversationId;
    }

    public void setConversationId(long conversationId) {
        this.conversationId = conversationId;
    }

    public long getTurnId() {
        return turnId;
    }

    public void setTurnId(long turnId) {
        this.turnId = turnId;
    }

    public long getTriggerMessageId() {
        return triggerMessageId;
    }

    public void setTriggerMessageId(long triggerMessageId) {
        this.triggerMessageId = triggerMessageId;
    }

    public long getTriggerSeq() {
        return triggerSeq;
    }

    public void setTriggerSeq(long triggerSeq) {
        this.triggerSeq = triggerSeq;
    }

    public long getAgentId() {
        return agentId;
    }

    public void setAgentId(long agentId) {
        this.agentId = agentId;
    }

    public long getMembershipId() {
        return membershipId;
    }

    public void setMembershipId(long membershipId) {
        this.membershipId = membershipId;
    }

    public long getContextEpoch() {
        return contextEpoch;
    }

    public void setContextEpoch(long contextEpoch) {
        this.contextEpoch = contextEpoch;
    }

    public long getContextFromSeq() {
        return contextFromSeq;
    }

    public void setContextFromSeq(long contextFromSeq) {
        this.contextFromSeq = contextFromSeq;
    }

    public long getContextToSeq() {
        return contextToSeq;
    }

    public void setContextToSeq(long contextToSeq) {
        this.contextToSeq = contextToSeq;
    }

    public String getPromptVersion() {
        return promptVersion;
    }

    public void setPromptVersion(String promptVersion) {
        this.promptVersion = promptVersion;
    }

    public TurnState getState() {
        return state;
    }

    public void setState(TurnState state) {
        this.state = state;
    }

    public long getStateVersion() {
        return stateVersion;
    }

    public void setStateVersion(long stateVersion) {
        this.stateVersion = stateVersion;
    }

    public Instant getTriggerSentAt() {
        return triggerSentAt;
    }

    public void setTriggerSentAt(Instant triggerSentAt) {
        this.triggerSentAt = triggerSentAt;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }

    public void setReceivedAt(Instant receivedAt) {
        this.receivedAt = receivedAt;
    }

    public String getResultDigest() {
        return resultDigest;
    }

    public void setResultDigest(String resultDigest) {
        this.resultDigest = resultDigest;
    }

    public Long getReplyMessageId() {
        return replyMessageId;
    }

    public void setReplyMessageId(Long replyMessageId) {
        this.replyMessageId = replyMessageId;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getCancelReason() {
        return cancelReason;
    }

    public void setCancelReason(String cancelReason) {
        this.cancelReason = cancelReason;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }

    public void setResolvedAt(Instant resolvedAt) {
        this.resolvedAt = resolvedAt;
    }

    public Long getTriggerSenderId() {
        return triggerSenderId;
    }

    public void setTriggerSenderId(Long triggerSenderId) {
        this.triggerSenderId = triggerSenderId;
    }

    public UserType getTriggerSenderType() {
        return triggerSenderType;
    }

    public void setTriggerSenderType(UserType triggerSenderType) {
        this.triggerSenderType = triggerSenderType;
    }

    public Long getTriggerMembershipId() {
        return triggerMembershipId;
    }

    public void setTriggerMembershipId(Long triggerMembershipId) {
        this.triggerMembershipId = triggerMembershipId;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(Long ownerId) {
        this.ownerId = ownerId;
    }

    public long getRecoveryGeneration() {
        return recoveryGeneration;
    }

    public void setRecoveryGeneration(long recoveryGeneration) {
        this.recoveryGeneration = recoveryGeneration;
    }

    public Instant getSentAt() {
        return sentAt;
    }

    public void setSentAt(Instant sentAt) {
        this.sentAt = sentAt;
    }

    public String getSentConnectionId() {
        return sentConnectionId;
    }

    public void setSentConnectionId(String sentConnectionId) {
        this.sentConnectionId = sentConnectionId;
    }

    public boolean isInFlight() {
        return inFlight;
    }

    public void setInFlight(boolean inFlight) {
        this.inFlight = inFlight;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
