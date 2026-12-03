package com.duofolk.chat.events.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.events.entity.ChatLifecycleOperationDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface ChatLifecycleOperationMapper extends BaseMapper<ChatLifecycleOperationDO> {
    int insertOperation(ChatLifecycleOperationDO operation);

    ChatLifecycleOperationDO find(@Param("eventId") String eventId);

    /** The batch transaction's first statement: the operation row, locked against a second worker. */
    ChatLifecycleOperationDO lock(@Param("eventId") String eventId);

    int advance(
            @Param("eventId") String eventId,
            @Param("cursor") long cursor,
            @Param("completed") boolean completed,
            @Param("claimSeconds") int claimSeconds);

    int receiptSent(@Param("eventId") String eventId);

    /** Claims up to {@code limit} open operations nobody holds; read them back with {@link #listClaimed}. */
    int claimOpen(@Param("token") String token, @Param("claimSeconds") int claimSeconds, @Param("limit") int limit);

    int claim(@Param("eventId") String eventId, @Param("token") String token, @Param("claimSeconds") int claimSeconds);

    List<String> listClaimed(@Param("token") String token);

    int release(@Param("eventId") String eventId);
}
