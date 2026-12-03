package com.duofolk.chat.delivery.entity;

import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.messaging.model.GroupStatus;

/**
 * A turn read for its result, with everything that decides whether it may still publish, read by the same
 * statement: its conversation's kind and friendship, the group's status, the Agent's and the sender's
 * memberships, whether the trigger is still live, and the Agent's current context epoch.
 */
public class TurnResultLockDO extends AgentTurnDO {
    private ConversationKind conversationKind;
    private boolean relationshipActive;
    private GroupStatus groupStatus;
    private boolean agentMember;
    private boolean senderMember;
    private boolean triggerLive;
    private Long currentEpoch;

    public ConversationKind getConversationKind() {
        return conversationKind;
    }

    public void setConversationKind(ConversationKind conversationKind) {
        this.conversationKind = conversationKind;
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

    public boolean isAgentMember() {
        return agentMember;
    }

    public void setAgentMember(boolean agentMember) {
        this.agentMember = agentMember;
    }

    public boolean isSenderMember() {
        return senderMember;
    }

    public void setSenderMember(boolean senderMember) {
        this.senderMember = senderMember;
    }

    public boolean isTriggerLive() {
        return triggerLive;
    }

    public void setTriggerLive(boolean triggerLive) {
        this.triggerLive = triggerLive;
    }

    public Long getCurrentEpoch() {
        return currentEpoch;
    }

    public void setCurrentEpoch(Long currentEpoch) {
        this.currentEpoch = currentEpoch;
    }
}
