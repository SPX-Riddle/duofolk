package com.duofolk.chat.messaging.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("message_quote")
public class MessageQuoteDO {
    @TableField("conversation_id")
    private long conversationId;

    @TableField("message_id")
    private long messageId;

    @TableField("quote_index")
    private int quoteIndex;

    @TableField("source_message_id")
    private long sourceMessageId;

    public long getConversationId() {
        return conversationId;
    }

    public void setConversationId(long conversationId) {
        this.conversationId = conversationId;
    }

    public long getMessageId() {
        return messageId;
    }

    public void setMessageId(long messageId) {
        this.messageId = messageId;
    }

    public int getQuoteIndex() {
        return quoteIndex;
    }

    public void setQuoteIndex(int quoteIndex) {
        this.quoteIndex = quoteIndex;
    }

    public long getSourceMessageId() {
        return sourceMessageId;
    }

    public void setSourceMessageId(long sourceMessageId) {
        this.sourceMessageId = sourceMessageId;
    }
}
