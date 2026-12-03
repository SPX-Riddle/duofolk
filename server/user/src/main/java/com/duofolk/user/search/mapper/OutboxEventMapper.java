package com.duofolk.user.search.mapper;

import com.duofolk.user.search.entity.SearchEventRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface OutboxEventMapper {
    List<SearchEventRow> findUnindexed();

    List<SearchEventRow> findEvents(@Param("eventIds") List<String> eventIds);
}
