package com.duofolk.chat.events.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.duofolk.chat.events.entity.ChatAccountEventDO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ChatAccountEventMapper extends BaseMapper<ChatAccountEventDO> {
    /** Records the event; 0 when this event or task was recorded before, so its effects already committed. */
    int insertReceived(ChatAccountEventDO event);
}
