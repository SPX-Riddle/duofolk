package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.mapper.MessageAttachmentMapper;
import com.duofolk.chat.messaging.mapper.MessageDeletionMapper;
import com.duofolk.chat.messaging.mapper.MessageMapper;
import com.duofolk.chat.messaging.model.MessageKind;
import com.duofolk.chat.messaging.model.MessageStatus;
import com.duofolk.chat.user.model.UserType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Objects;

import static com.duofolk.chat.messaging.ChatValues.fail;

/** Recall and personal deletion of messages, including their derived rows. */
@Service
public class MessageMutations {
    private final ConversationStore db;
    private final TurnBridge turns;
    private final MessageMapper messages;
    private final MessageDeletionMapper deletions;
    private final MessageAttachmentMapper messageAttachments;
    /** Lazy: notifications read conversation views, which depend on this class. */
    private final ObjectProvider<ConversationNotifications> notifications;

    public MessageMutations(
            ConversationStore db,
            TurnBridge turns,
            MessageMapper messages,
            MessageDeletionMapper deletions,
            MessageAttachmentMapper messageAttachments,
            ObjectProvider<ConversationNotifications> notifications) {
        this.db = db;
        this.turns = turns;
        this.messages = messages;
        this.deletions = deletions;
        this.messageAttachments = messageAttachments;
        this.notifications = notifications;
    }

    /**
     * One transaction that locks only the message row, first: the sender, or the owner of the Agent that sent it,
     * as the Agent's member row records them, recalls it with everything derived from it. The messages that quote
     * it get a new version, all in one statement, so their quotes show it as unavailable.
     */
    public void recall(ChatActor actor, long conversation, long message, int recallSeconds, int ownerRecallSeconds) {
        db.transactions().execute(status -> {
            var row = messages.lockForRecall(conversation, message, actor.id());
            if (row == null) {
                throw fail("NOT_FOUND");
            }
            boolean agentOwner = actor.type() == UserType.HUMAN
                    && row.getSenderType() == UserType.AGENT
                    && Objects.equals(row.getSenderOwnerId(), actor.id());
            Long visibleFrom = agentOwner ? row.getSenderVisibleFrom() : row.getActorVisibleFrom();
            if (visibleFrom == null || row.getSeq() < visibleFrom || row.getKind() != MessageKind.USER) {
                throw fail("NOT_FOUND");
            }
            if (!Objects.equals(row.getSenderId(), actor.id()) && !agentOwner) {
                throw fail("FORBIDDEN");
            }
            if (row.getStatus() == MessageStatus.RECALLED) {
                return null;
            }
            Instant sent = row.getSentAt();
            if (sent.plusSeconds(agentOwner ? ownerRecallSeconds : recallSeconds)
                    .isBefore(Instant.now())) {
                throw fail("RECALL_EXPIRED");
            }
            turns.cancelMessage(conversation, message, "messageRecalled");
            messages.recall(conversation, message);
            messages.deleteDerived(conversation, message);
            messageAttachments.recall(conversation, message);
            db.index(conversation, message, row.getMessageVersion() + 1, sent, "delete");
            var quoting = row.quoting();
            if (!quoting.isEmpty()) {
                messages.incrementVersions(conversation, quoting);
            }
            var changed = new ArrayList<Long>(quoting.size() + 1);
            changed.add(message);
            changed.addAll(quoting);
            notifications.ifAvailable(changes -> changes.recalledAll(conversation, changed));
            return null;
        });
    }

    /**
     * One statement that deletes the message for the member if they can see it. Only when it wrote nothing, a second
     * statement tells a message they cannot see from one they deleted already.
     */
    public void delete(ChatActor actor, long conversation, long message) {
        if (deletions.insertVisible(conversation, actor.id(), message, Instant.now()) > 0) {
            notifications.ifAvailable(changes -> changes.self(
                    actor.id(), "messageRemoved", conversation, ChatValues.map("messageId", Long.toString(message))));
            return;
        }
        if (messages.countVisibleBy(conversation, message, actor.id()) == 0) {
            throw fail("NOT_FOUND");
        }
    }
}
