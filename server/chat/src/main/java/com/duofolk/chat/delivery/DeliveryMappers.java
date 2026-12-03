package com.duofolk.chat.delivery;

import com.duofolk.chat.attachment.mapper.AttachmentUploadMapper;
import com.duofolk.chat.conversation.mapper.ConversationMapper;
import com.duofolk.chat.conversation.mapper.ConversationMemberMapper;
import com.duofolk.chat.delivery.mapper.AgentContextMapper;
import com.duofolk.chat.delivery.mapper.AgentContextVersionMapper;
import com.duofolk.chat.delivery.mapper.AgentLastOnlineMapper;
import com.duofolk.chat.delivery.mapper.AgentTurnMapper;
import com.duofolk.chat.delivery.mapper.TurnMemberFenceMapper;
import com.duofolk.chat.delivery.mapper.TurnResetReceiptMapper;
import com.duofolk.chat.delivery.mapper.TurnThinkingMapper;
import com.duofolk.chat.messaging.mapper.ChatGroupMapper;
import com.duofolk.chat.messaging.mapper.MessageDeletionMapper;
import com.duofolk.chat.messaging.mapper.MessageForwardEntryMapper;
import com.duofolk.chat.messaging.mapper.MessageMapper;
import org.springframework.stereotype.Component;

/** The tables turn delivery reads and writes, passed as one dependency to the delivery classes. */
/** The tables of agent turn delivery, injected as one parameter. */
@Component
public record DeliveryMappers(
        AgentTurnMapper turns,
        AgentContextMapper contexts,
        AgentContextVersionMapper versions,
        TurnMemberFenceMapper fences,
        TurnResetReceiptMapper resets,
        TurnThinkingMapper thinking,
        AgentLastOnlineMapper lastOnline,
        ConversationMapper conversations,
        ConversationMemberMapper members,
        ChatGroupMapper groups,
        MessageMapper messages,
        MessageDeletionMapper deletions,
        MessageForwardEntryMapper forwardEntries,
        AttachmentUploadMapper uploads) {}
