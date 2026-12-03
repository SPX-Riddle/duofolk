package com.duofolk.chat.messaging;

import com.duofolk.chat.messaging.mapper.MessageMapper;
import com.duofolk.chat.messaging.mapper.MessageReactionMapper;
import org.springframework.stereotype.Service;

import java.util.Set;

import static com.duofolk.chat.messaging.ChatValues.fail;

/**
 * A member's reaction to a message: one conditional statement that checks the message and the conversation as it
 * writes, and the message's new version in the same transaction. The friendship of a direct conversation is its
 * {@code relationship_active}; nothing asks the user service and nothing is rendered here.
 */
@Service
public class MessageReactions {
    // Mirrors protocol/http/v1/conversations/reaction.schema.json.
    private static final Set<String> EMOJI = Set.of(
            "👍", "❤️", "😂", "😊", "🎉", "🙏", "👏", "🔥", "🙂", "😄", "😁", "🤣", "😅", "😉", "😍", "🥰", "😎", "🤗",
            "🥳", "🤔", "😮", "😱", "🤯", "😴", "😢", "😭", "🥺", "😡", "🙈", "👀", "💯", "✨", "👋", "💪", "🙌", "👌",
            "🤝", "👎", "✅", "❌", "⭐", "🚀", "💡", "☕", "🎂", "🎁", "💔", "🌿");
    private final ConversationStore db;
    private final ConversationNotifications notifications;
    private final MessageReactionMapper reactions;
    private final MessageMapper messages;

    public MessageReactions(
            ConversationStore db,
            ConversationNotifications notifications,
            MessageReactionMapper reactions,
            MessageMapper messages) {
        this.db = db;
        this.notifications = notifications;
        this.reactions = reactions;
        this.messages = messages;
    }

    public void set(ChatActor actor, long conversation, long message, String emoji, Boolean active) {
        actor.human();
        if (emoji == null || !EMOJI.contains(emoji) || active == null) {
            throw fail("INVALID_ARGUMENT");
        }
        var cutoff = db.messageCutoff();
        boolean changed = Boolean.TRUE.equals(db.transactions().execute(status -> {
            int rows = active
                    ? reactions.insertIfAllowed(conversation, message, actor.id(), emoji, cutoff)
                    : reactions.deleteIfAllowed(conversation, message, actor.id(), emoji, cutoff);
            if (rows == 0) {
                return false;
            }
            messages.incrementVersion(conversation, message);
            notifications.recalled(conversation, message);
            return true;
        }));
        if (!changed) {
            refused(actor, conversation, message);
        }
    }

    /** Why a reaction changed nothing; nothing to say when it was set or unset already. */
    private void refused(ChatActor actor, long conversation, long message) {
        var check = reactions.selectReactionCheck(conversation, message, actor.id(), db.messageCutoff());
        if (check == null) {
            throw fail("NOT_FOUND");
        }
        String kind = String.valueOf(check.get("kind"));
        if (kind.equals("direct") && !truth(check.get("relationshipActive"))) {
            throw fail("NOT_FRIENDS");
        }
        if (kind.equals("system") || kind.equals("group") && !"active".equals(check.get("groupStatus"))) {
            throw fail("FORBIDDEN");
        }
        if (!(check.get("reactable") instanceof Number count) || count.longValue() == 0) {
            throw fail("NOT_FOUND");
        }
    }

    private static boolean truth(Object value) {
        return value instanceof Boolean flag ? flag : value instanceof Number number && number.intValue() != 0;
    }
}
