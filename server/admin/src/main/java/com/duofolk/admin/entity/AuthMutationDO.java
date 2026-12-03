package com.duofolk.admin.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.duofolk.admin.model.AuthMutationState;

import java.time.Instant;

@TableName("auth_mutation")
public class AuthMutationDO {
    @TableId(value = "mutation_id", type = IdType.INPUT)
    private String mutationId;

    @TableField("subject_id")
    private long subjectId;

    @TableField("state")
    private AuthMutationState state;

    @TableField("base_version")
    private long baseVersion;

    @TableField("next_version")
    private long nextVersion;

    @TableField("previous_guard")
    private String previousGuard;

    @TableField("next_guard")
    private String nextGuard;

    @TableField("keep_digest")
    private String keepDigest;

    @TableField("created_at")
    private Instant createdAt;

    @TableField("updated_at")
    private Instant updatedAt;

    public String getMutationId() {
        return mutationId;
    }

    public void setMutationId(String mutationId) {
        this.mutationId = mutationId;
    }

    public long getSubjectId() {
        return subjectId;
    }

    public void setSubjectId(long subjectId) {
        this.subjectId = subjectId;
    }

    public AuthMutationState getState() {
        return state;
    }

    public void setState(AuthMutationState state) {
        this.state = state;
    }

    public long getBaseVersion() {
        return baseVersion;
    }

    public void setBaseVersion(long baseVersion) {
        this.baseVersion = baseVersion;
    }

    public long getNextVersion() {
        return nextVersion;
    }

    public void setNextVersion(long nextVersion) {
        this.nextVersion = nextVersion;
    }

    public String getPreviousGuard() {
        return previousGuard;
    }

    public void setPreviousGuard(String previousGuard) {
        this.previousGuard = previousGuard;
    }

    public String getNextGuard() {
        return nextGuard;
    }

    public void setNextGuard(String nextGuard) {
        this.nextGuard = nextGuard;
    }

    public String getKeepDigest() {
        return keepDigest;
    }

    public void setKeepDigest(String keepDigest) {
        this.keepDigest = keepDigest;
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
