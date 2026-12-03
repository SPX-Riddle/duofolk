package com.duofolk.user.account.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("user_id_sequence")
public class UserIdSequenceDO {
    @TableId(value = "singleton_id", type = IdType.INPUT)
    private Integer singletonId;

    @TableField("issued_value")
    private long issuedValue;

    public Integer getSingletonId() {
        return singletonId;
    }

    public void setSingletonId(Integer singletonId) {
        this.singletonId = singletonId;
    }

    public long getIssuedValue() {
        return issuedValue;
    }

    public void setIssuedValue(long issuedValue) {
        this.issuedValue = issuedValue;
    }
}
