package com.duofolk.chat.delivery.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("agent_context")
public class AgentContextDO {
    @TableField("conversation_id")
    private long conversationId;

    @TableField("agent_id")
    private long agentId;

    @TableField("context_epoch")
    private long contextEpoch;

    public long getConversationId() {
        return conversationId;
    }

    public void setConversationId(long conversationId) {
        this.conversationId = conversationId;
    }

    public long getAgentId() {
        return agentId;
    }

    public void setAgentId(long agentId) {
        this.agentId = agentId;
    }

    public long getContextEpoch() {
        return contextEpoch;
    }

    public void setContextEpoch(long contextEpoch) {
        this.contextEpoch = contextEpoch;
    }
}
