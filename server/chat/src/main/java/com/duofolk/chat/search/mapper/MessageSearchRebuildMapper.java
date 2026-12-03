package com.duofolk.chat.search.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.search.entity.MessageSearchRebuildDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface MessageSearchRebuildMapper extends BaseMapper<MessageSearchRebuildDO> {
    long countBuilding();

    int start(@Param("generation") String generation);

    MessageSearchRebuildDO findBuilding();

    int finish(@Param("generation") String generation);

    int advance(
            @Param("generation") String generation,
            @Param("fromConversation") long fromConversation,
            @Param("fromMessage") long fromMessage,
            @Param("toConversation") long toConversation,
            @Param("toMessage") long toMessage);
}
