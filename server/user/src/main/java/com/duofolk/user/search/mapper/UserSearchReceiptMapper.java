package com.duofolk.user.search.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.user.search.entity.UserSearchReceiptDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface UserSearchReceiptMapper extends BaseMapper<UserSearchReceiptDO> {
    /** One statement; a receipt that exists already is kept. */
    int insertReceipts(@Param("eventIds") List<String> eventIds);

    /** The events among these that have a receipt. */
    List<String> findIndexed(@Param("eventIds") List<String> eventIds);
}
