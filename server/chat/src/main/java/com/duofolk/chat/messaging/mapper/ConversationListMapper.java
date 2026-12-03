package com.duofolk.chat.messaging.mapper;

import com.duofolk.chat.messaging.entity.LatestMessageDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** The reads behind conversation summaries, each for a whole page of conversations at once. */
@Mapper
public interface ConversationListMapper {
    List<Map<String, Object>> listForUser(
            @Param("userId") long userId,
            @Param("conversationId") Long conversationId,
            @Param("beforeTime") Instant beforeTime,
            @Param("beforeId") long beforeId,
            @Param("skipHidden") boolean skipHidden,
            @Param("limit") int limit);

    /** {@link #listForUser}'s row of one conversation for each of these members, with their {@code userId}. */
    List<Map<String, Object>> listForMembers(
            @Param("conversationId") long conversationId, @Param("userIds") Collection<Long> userIds);

    /** {@link #listForUser}'s rows of these conversations of one member, hidden or not, in no particular order. */
    List<Map<String, Object>> listForUserIn(
            @Param("userId") long userId, @Param("conversationIds") Collection<Long> conversationIds);

    /**
     * For each of these members in each of these conversations, the newest message they can see: from their
     * visible start on, not deleted for them and within retention. A member who sees none is absent.
     */
    List<LatestMessageDO> listLatest(
            @Param("userIds") Collection<Long> userIds,
            @Param("conversationIds") Collection<Long> conversationIds,
            @Param("cutoff") Instant cutoff);

    /**
     * Each member's unread count in each conversation (09 section 6.5): messages after their read position that they
     * can see, from others, normal and not deleted for them, plus the notices of a system conversation; at most
     * {@code cap} are counted. As {@code conversationId}, {@code userId}, {@code readSeq} and {@code unread}.
     */
    List<Map<String, Object>> listUnread(
            @Param("userIds") Collection<Long> userIds,
            @Param("conversationIds") Collection<Long> conversationIds,
            @Param("cutoff") Instant cutoff,
            @Param("cap") int cap);

    /** Name, status and member count of each group, as {@code id}, {@code name}, {@code status}, {@code members}. */
    List<Map<String, Object>> listGroups(@Param("ids") Collection<Long> ids);
}
