package com.duofolk.user.account.entity;

import com.duofolk.user.account.model.InviteStatus;

import java.time.Instant;

/** One invitation with its batch note. */
public class InviteRow {
    private String code;
    private String batchId;
    private InviteStatus status;
    private String note;
    private String usedEmail;
    private Instant usedAt;

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getBatchId() {
        return batchId;
    }

    public void setBatchId(String batchId) {
        this.batchId = batchId;
    }

    public InviteStatus getStatus() {
        return status;
    }

    public void setStatus(InviteStatus status) {
        this.status = status;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public String getUsedEmail() {
        return usedEmail;
    }

    public void setUsedEmail(String usedEmail) {
        this.usedEmail = usedEmail;
    }

    public Instant getUsedAt() {
        return usedAt;
    }

    public void setUsedAt(Instant usedAt) {
        this.usedAt = usedAt;
    }
}
