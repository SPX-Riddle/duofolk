package com.duofolk.chat.messaging.entity;

import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.conversation.model.ConversationKind;

/**
 * A row of {@code insertReadingMembers}: whether the insert wrote the message, the conversation's kind and a member
 * who sees it. A row without a member (no user type) only carries the insert's result and the kind.
 */
public class SentMemberDO extends ConversationMemberDO {
    private int inserted;
    private ConversationKind conversationKind;

    public int getInserted() {
        return inserted;
    }

    public void setInserted(int inserted) {
        this.inserted = inserted;
    }

    public ConversationKind getConversationKind() {
        return conversationKind;
    }

    public void setConversationKind(ConversationKind conversationKind) {
        this.conversationKind = conversationKind;
    }

    public boolean hasMember() {
        return getUserType() != null;
    }
}
