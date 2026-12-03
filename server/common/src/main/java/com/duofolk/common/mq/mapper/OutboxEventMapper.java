package com.duofolk.common.mq.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.common.mq.entity.OutboxEventDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;

@Mapper
public interface OutboxEventMapper extends BaseMapper<OutboxEventDO> {
    int insertEvent(OutboxEventDO event);

    int insertEnumerated(@Param("events") List<OutboxEventDO> events);

    String lockEvent(@Param("eventId") String eventId);

    int setEnumeration(
            @Param("eventId") String eventId, @Param("cursor") String cursor, @Param("complete") boolean complete);

    List<String> lockCleanable(@Param("generation") long generation, @Param("watermark") Instant watermark);

    int deleteEvent(@Param("eventId") String eventId);
}
