package com.duofolk.chat.messaging.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.messaging.entity.ChatGroupDO;
import com.duofolk.chat.messaging.entity.LockedGroupDO;
import com.duofolk.chat.messaging.model.GroupStatus;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

@Mapper
public interface ChatGroupMapper extends BaseMapper<ChatGroupDO> {

    int insertGroup(ChatGroupDO group);

    ChatGroupDO findByRequest(@Param("creatorId") long creatorId, @Param("clientRequestId") String clientRequestId);

    LockedGroupDO lockGroup(@Param("conversationId") long conversationId, @Param("userIds") Collection<Long> userIds);

    GroupStatus selectStatus(@Param("conversationId") long conversationId);

    int updateStatus(@Param("conversationId") long conversationId, @Param("status") GroupStatus status);

    int updateName(@Param("conversationId") long conversationId, @Param("name") String name);

    int updateOwner(@Param("conversationId") long conversationId, @Param("ownerId") long ownerId);

    List<ChatGroupDO> listAll();

    String selectName(@Param("conversationId") long conversationId);
}
