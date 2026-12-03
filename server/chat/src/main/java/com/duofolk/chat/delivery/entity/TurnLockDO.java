package com.duofolk.chat.delivery.entity;

import com.duofolk.chat.conversation.entity.ConversationDO;
import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.messaging.model.GroupStatus;

/**
 * One row of a conversation lock taken for turn work: the conversation, its group, and one Agent's member row,
 * current context version and current connection. The Agent columns are null when the Agent has no context in the
 * conversation yet; the member row and the connection are read only to send.
 */
public class TurnLockDO {
    private ConversationDO conversation;
    private GroupStatus groupStatus;
    private String groupName;
    private ConversationMemberDO member;
    private Long agentId;
    private Long contextEpoch;
    private Long contextFromSeq;
    private String contextKey;
    private String currentConnection;

    public ConversationDO getConversation() {
        return conversation;
    }

    public void setConversation(ConversationDO conversation) {
        this.conversation = conversation;
    }

    public GroupStatus getGroupStatus() {
        return groupStatus;
    }

    public void setGroupStatus(GroupStatus groupStatus) {
        this.groupStatus = groupStatus;
    }

    public String getGroupName() {
        return groupName;
    }

    public void setGroupName(String groupName) {
        this.groupName = groupName;
    }

    public ConversationMemberDO getMember() {
        return member;
    }

    public void setMember(ConversationMemberDO member) {
        this.member = member;
    }

    public Long getAgentId() {
        return agentId;
    }

    public void setAgentId(Long agentId) {
        this.agentId = agentId;
    }

    public Long getContextEpoch() {
        return contextEpoch;
    }

    public void setContextEpoch(Long contextEpoch) {
        this.contextEpoch = contextEpoch;
    }

    public Long getContextFromSeq() {
        return contextFromSeq;
    }

    public void setContextFromSeq(Long contextFromSeq) {
        this.contextFromSeq = contextFromSeq;
    }

    public String getContextKey() {
        return contextKey;
    }

    public void setContextKey(String contextKey) {
        this.contextKey = contextKey;
    }

    public String getCurrentConnection() {
        return currentConnection;
    }

    public void setCurrentConnection(String currentConnection) {
        this.currentConnection = currentConnection;
    }
}
