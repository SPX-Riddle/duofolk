package com.duofolk.chat.conversation.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.conversation.entity.ConversationDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;
import java.util.Map;

@Mapper
public interface ConversationMapper extends BaseMapper<ConversationDO> {
    ConversationDO lockById(long id);

    int insertNew(@Param("rows") List<ConversationDO> rows);

    /** {@code friendship} null leaves the relationship as it is, {@code seq} null the sequence. */
    int applyCreation(
            @Param("id") long id,
            @Param("friendship") Boolean friendship,
            @Param("firstVersion") long firstVersion,
            @Param("secondVersion") long secondVersion,
            @Param("seq") Long seq);

    int raiseLastSeq(@Param("seqs") Map<Long, Long> seqs);

    List<ConversationDO> listSystem(@Param("userIds") Collection<Long> userIds);

    List<ConversationDO> listMemberships(
            @Param("userId") long userId, @Param("after") long after, @Param("limit") int limit);

    List<ConversationDO> lockAll(@Param("ids") Collection<Long> ids);

    ConversationDO findDirect(@Param("first") long first, @Param("second") long second);

    int setLastSeq(@Param("id") long id, @Param("seq") long seq);
}
