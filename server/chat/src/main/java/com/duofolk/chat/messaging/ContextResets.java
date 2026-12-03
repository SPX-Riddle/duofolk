package com.duofolk.chat.messaging;

import com.duofolk.chat.conversation.ConversationSequences;
import com.duofolk.chat.user.UserProfile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.Map;

import static com.duofolk.chat.messaging.ChatValues.requestId;

/** Starts a new Agent context in a conversation ("new context" in the client). */
@Service
public class ContextResets {
    private final ConversationStore db;
    private final TurnBridge turns;
    private final ConversationSequences sequences;

    public ContextResets(ConversationStore db, TurnBridge turns, ConversationSequences sequences) {
        this.db = db;
        this.turns = turns;
        this.sequences = sequences;
    }

    /**
     * Profiles are read from the user service and the reset notice's number is taken before the transaction; the
     * reset itself commits with the membership check. A number the counter handed out twice (09 section 6.3)
     * raises the counter and runs the transaction once more.
     */
    public Map<String, Object> reset(ChatActor actor, long conversation, String clientRequestId) {
        actor.human();
        requestId(clientRequestId);
        var profiles = turns.prepare(conversation);
        try {
            return reset(actor, conversation, clientRequestId, profiles, sequences.next(conversation));
        } catch (DuplicateKeyException collision) {
            if (!String.valueOf(collision.getMessage()).contains("uq_message_sequence")) {
                throw collision;
            }
            sequences.recover(conversation);
            return reset(actor, conversation, clientRequestId, profiles, sequences.next(conversation));
        }
    }

    private Map<String, Object> reset(
            ChatActor actor, long conversation, String clientRequestId, Map<Long, UserProfile> profiles, long seq) {
        return db.transactions().execute(status -> turns.reset(actor, conversation, clientRequestId, profiles, seq));
    }
}
