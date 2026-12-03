package com.duofolk.chat.messaging.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.entity.MessageIndexTaskDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;

@Mapper
public interface MessageIndexTaskMapper extends BaseMapper<MessageIndexTaskDO> {
    /** {@code upsert} for several messages of one conversation, each at its current version and time. */
    int upsertAll(
            @Param("conversationId") long conversationId,
            @Param("rows") List<MessageDO> rows,
            @Param("operation") String operation);

    /** {@code upsert} for a page of messages of any conversations, as the rows were read; one statement. */
    int upsertPage(@Param("rows") List<MessageDO> rows);

    int upsert(
            @Param("conversationId") long conversationId,
            @Param("messageId") long messageId,
            @Param("version") long version,
            @Param("sentAt") Instant sentAt,
            @Param("operation") String operation);

    List<MessageIndexTaskDO> listPending(@Param("limit") int limit);

    List<MessageIndexTaskDO> listDue(@Param("limit") int limit);

    long countPending();

    long countPendingBetween(@Param("from") Instant from, @Param("to") Instant to);

    boolean existsCompletedAfter(@Param("from") Instant from, @Param("to") Instant to, @Param("after") Instant after);

    List<MessageIndexTaskDO> listCompletedFrom(
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("since") Instant since,
            @Param("limit") int limit);

    int requeue(@Param("tasks") List<MessageIndexTaskDO> tasks);

    Long findVersion(@Param("conversationId") long conversationId, @Param("messageId") long messageId);
}
