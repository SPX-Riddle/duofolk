package com.duofolk.chat.messaging.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.chat.messaging.model.MessageKind;
import com.duofolk.chat.messaging.model.MessageStatus;
import com.duofolk.chat.user.model.UserType;

import java.time.Instant;

@TableName("message")
public class MessageDO {
    @TableField("conversation_id")
    private long conversationId;

    @TableField("id")
    private long id;

    @TableField("seq")
    private long seq;

    @TableField("kind")
    private MessageKind kind;

    @TableField("sender_id")
    private Long senderId;

    @TableField("sender_type")
    private UserType senderType;

    @TableField("content")
    private String content;

    @TableField("mentions")
    private String mentions;

    @TableField("status")
    private MessageStatus status;

    @TableField("message_version")
    private long messageVersion;

    @TableField("request_kind")
    private String requestKind;

    @TableField("client_request_id")
    private String clientRequestId;

    @TableField("request_digest")
    private String requestDigest;

    @TableField("turn_id")
    private Long turnId;

    @TableField("sent_at")
    private Instant sentAt;

    @TableField("trigger_message_id")
    private Long triggerMessageId;

    @TableField("quote_message_id")
    private Long quoteMessageId;

    public long getConversationId() {
        return conversationId;
    }

    public void setConversationId(long conversationId) {
        this.conversationId = conversationId;
    }

    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public long getSeq() {
        return seq;
    }

    public void setSeq(long seq) {
        this.seq = seq;
    }

    public MessageKind getKind() {
        return kind;
    }

    public void setKind(MessageKind kind) {
        this.kind = kind;
    }

    public Long getSenderId() {
        return senderId;
    }

    public void setSenderId(Long senderId) {
        this.senderId = senderId;
    }

    public UserType getSenderType() {
        return senderType;
    }

    public void setSenderType(UserType senderType) {
        this.senderType = senderType;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getMentions() {
        return mentions;
    }

    public void setMentions(String mentions) {
        this.mentions = mentions;
    }

    public MessageStatus getStatus() {
        return status;
    }

    public void setStatus(MessageStatus status) {
        this.status = status;
    }

    public long getMessageVersion() {
        return messageVersion;
    }

    public void setMessageVersion(long messageVersion) {
        this.messageVersion = messageVersion;
    }

    public String getRequestKind() {
        return requestKind;
    }

    public void setRequestKind(String requestKind) {
        this.requestKind = requestKind;
    }

    public String getClientRequestId() {
        return clientRequestId;
    }

    public void setClientRequestId(String clientRequestId) {
        this.clientRequestId = clientRequestId;
    }

    public String getRequestDigest() {
        return requestDigest;
    }

    public void setRequestDigest(String requestDigest) {
        this.requestDigest = requestDigest;
    }

    public Long getTurnId() {
        return turnId;
    }

    public void setTurnId(Long turnId) {
        this.turnId = turnId;
    }

    public Instant getSentAt() {
        return sentAt;
    }

    public void setSentAt(Instant sentAt) {
        this.sentAt = sentAt;
    }

    public Long getTriggerMessageId() {
        return triggerMessageId;
    }

    public void setTriggerMessageId(Long triggerMessageId) {
        this.triggerMessageId = triggerMessageId;
    }

    public Long getQuoteMessageId() {
        return quoteMessageId;
    }

    public void setQuoteMessageId(Long quoteMessageId) {
        this.quoteMessageId = quoteMessageId;
    }

    /** 0 until the message was delivered after its creation or recall; see MessageFanout. */
    @TableField("fanout_state")
    private int fanoutState;

    public int getFanoutState() {
        return fanoutState;
    }

    public void setFanoutState(int fanoutState) {
        this.fanoutState = fanoutState;
    }
}
