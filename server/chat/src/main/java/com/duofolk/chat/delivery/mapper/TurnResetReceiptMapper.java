package com.duofolk.chat.delivery.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.delivery.entity.TurnResetReceiptDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;

@Mapper
public interface TurnResetReceiptMapper extends BaseMapper<TurnResetReceiptDO> {
    String selectResult(
            @Param("conversationId") long conversationId,
            @Param("actorId") long actorId,
            @Param("requestId") String requestId);

    long countSince(
            @Param("conversationId") long conversationId,
            @Param("actorId") long actorId,
            @Param("since") Instant since);

    int insertReceipt(TurnResetReceiptDO receipt);
}
