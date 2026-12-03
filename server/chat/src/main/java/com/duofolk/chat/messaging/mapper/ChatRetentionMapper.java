package com.duofolk.chat.messaging.mapper;

import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.model.RowKey;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

/** Pages of what retention removes, each read and removed with a fixed number of statements. */
@Mapper
public interface ChatRetentionMapper {
    /** The oldest messages sent before the cutoff, in any conversation: key, number, version, time and turn. */
    List<MessageDO> listExpiredMessages(@Param("cutoff") Instant cutoff, @Param("limit") int limit);

    /**
     * Removes the messages and everything attached to them, queues their search index deletions and moves each
     * conversation's expiry mark to its first remaining message (or past its last one): one request of several
     * statements, for the caller's transaction. {@code conversations} are the distinct conversations of
     * {@code rows}, {@code turns} the turns whose replies they are.
     */
    int deleteMessages(
            @Param("rows") List<MessageDO> rows,
            @Param("conversations") Collection<Long> conversations,
            @Param("turns") Collection<RowKey> turns);

    /** Turns that ended and released their slot before the cutoff, which their trigger was sent before too. */
    List<RowKey> listExpiredTurns(@Param("cutoff") Instant cutoff, @Param("limit") int limit);

    /** Removes these ended turns with their thinking, in one statement. */
    int deleteTurns(@Param("turns") Collection<RowKey> turns);
}
