package com.duofolk.common.mq.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.common.mq.entity.ConsumedEventDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ConsumedEventMapper extends BaseMapper<ConsumedEventDO> {
    int insertConsumed(
            @Param("consumer") String consumer, @Param("eventId") String eventId, @Param("targetKey") String targetKey);
}
