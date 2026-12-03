package com.duofolk.user.search.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("user_search_state")
public class UserSearchStateDO {
    @TableId(value = "singleton_id", type = IdType.INPUT)
    private Integer singletonId;

    @TableField("index_name")
    private String indexName;

    @TableField("scan_id")
    private long scanId;

    @TableField("ready")
    private boolean ready;

    public Integer getSingletonId() {
        return singletonId;
    }

    public void setSingletonId(Integer singletonId) {
        this.singletonId = singletonId;
    }

    public String getIndexName() {
        return indexName;
    }

    public void setIndexName(String indexName) {
        this.indexName = indexName;
    }

    public long getScanId() {
        return scanId;
    }

    public void setScanId(long scanId) {
        this.scanId = scanId;
    }

    public boolean isReady() {
        return ready;
    }

    public void setReady(boolean ready) {
        this.ready = ready;
    }
}
