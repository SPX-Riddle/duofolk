package com.duofolk.chat.delivery.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.delivery.entity.ReadableThinkingDO;
import com.duofolk.chat.delivery.entity.TurnThinkingDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;

@Mapper
public interface TurnThinkingMapper extends BaseMapper<TurnThinkingDO> {

    int deleteBefore(@Param("days") int days);

    /**
     * The turn's thinking retained since {@code since}, when the viewer can see the turn's reply, or its trigger
     * message if it has no reply; null otherwise. One statement.
     */
    ReadableThinkingDO selectReadable(
            @Param("conversationId") long conversationId,
            @Param("turnId") long turnId,
            @Param("viewer") long viewer,
            @Param("since") Instant since,
            @Param("cutoff") Instant cutoff);

    /** The thinking of the turn this message is the reply of, and of the turns it triggered that have no reply. */
    int deleteForMessage(@Param("conversationId") long conversationId, @Param("messageId") long messageId);

    int upsert(TurnThinkingDO thinking);
}
