package com.duofolk.chat.search.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/** The single rebuild cursor of the message search indices. */
@TableName("message_search_rebuild")
public class MessageSearchRebuildDO {
    @TableId(value = "id", type = IdType.INPUT)
    private int id;

    @TableField("generation")
    private String generation;

    @TableField("cursor_conversation")
    private long cursorConversation;

    @TableField("cursor_message")
    private long cursorMessage;

    @TableField("state")
    private String state;

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public String getGeneration() {
        return generation;
    }

    public void setGeneration(String generation) {
        this.generation = generation;
    }

    public long getCursorConversation() {
        return cursorConversation;
    }

    public void setCursorConversation(long cursorConversation) {
        this.cursorConversation = cursorConversation;
    }

    public long getCursorMessage() {
        return cursorMessage;
    }

    public void setCursorMessage(long cursorMessage) {
        this.cursorMessage = cursorMessage;
    }

    public String getState() {
        return state;
    }

    public void setState(String state) {
        this.state = state;
    }
}
