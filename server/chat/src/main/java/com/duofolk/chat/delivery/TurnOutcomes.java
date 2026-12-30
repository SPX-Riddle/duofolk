package com.duofolk.chat.delivery;

import com.duofolk.chat.attachment.entity.AttachmentUploadDO;
import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.delivery.entity.AgentTurnDO;
import com.duofolk.chat.delivery.entity.TurnThinkingDO;
import com.duofolk.chat.delivery.model.TurnState;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.chat.messaging.ChatValues;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.messaging.MessageService;
import com.duofolk.chat.messaging.dto.MessageContent;
import com.duofolk.chat.user.UserProfile;
import com.duofolk.chat.user.model.UserType;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.duofolk.chat.delivery.DeliveryValues.afterCommit;
import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;

/** Records a turn's one result and publishes the Agent's reply, inside the conversation transaction. */
final class TurnOutcomes {
    static final Pattern MENTION = Pattern.compile("@\\{([1-9][0-9]{0,18})}");

    private final TurnRecords records;
    private final ConversationStore db;
    private final DeliveryMappers data;
    private final ObjectProvider<MessageService> messages;

    TurnOutcomes(TurnRecords records, ObjectProvider<MessageService> messages) {
        this.records = records;
        this.db = records.db;
        this.data = records.data;
        this.messages = messages;
    }

    /**
     * The result's transaction takes no lock of its own: one statement reads the turn with whether it may still
     * publish, the reply is one conditional insert with the number taken before the transaction, and one
     * conditional update records the outcome and frees the slot. That update is where a concurrent stop or recall
     * meets the result: if the turn changed since it was read, {@link ConversationTurns.TurnChanged} rolls the
     * reply back and the caller decides again. Rows are written in the order every conversation transaction uses,
     * the conversation's (read by the insert) before the turn's. After the commit the sender sees the state as
     * written, and the reply is delivered from the row as inserted.
     */
    Map<String, Object> result(
            long agent,
            long conversation,
            long turn,
            TurnResults.Result result,
            Map<Long, UserProfile> displayProfiles,
            long replySeq) {
        var row = data.turns().findForResult(conversation, turn, db.messageCutoff());
        if (row == null || row.getAgentId() != agent) {
            throw fail("NOT_FOUND");
        }
        if (row.getResultDigest() != null) {
            if (!row.getResultDigest().equals(result.digest())) {
                throw fail("IDEMPOTENCY_CONFLICT");
            }
            records.release(row);
            return acknowledgement(row);
        }
        // Only a sent turn can have a result; a turn that already ended just frees its slot.
        if (!row.isInFlight() && !row.getState().terminal()) {
            throw fail("INVALID_MESSAGE");
        }
        if (!row.isInFlight() || !records.active(row)) {
            if (row.getState() == TurnState.CANCELLED && !"messageRecalled".equals(row.getCancelReason())) {
                saveThinking(row, result);
            }
            data.turns().setResultDigest(conversation, turn, result.digest());
            records.release(row);
            return acknowledgement(row);
        }
        Long reply = null;
        var owner = new ChatActor(agent, UserType.AGENT, row.getOwnerId());
        if (result.outcome() == TurnState.REPLIED) {
            var mentions = new ArrayList<String>();
            String body = row.getConversationKind() == ConversationKind.GROUP
                    ? resolveMentions(result.text(), displayProfiles, mentions)
                    : result.text();
            validateHandles(row, result.attachments());
            reply = messages.getObject()
                    .appendTurn(
                            owner,
                            conversation,
                            replySeq,
                            turn,
                            row.getTriggerMessageId(),
                            new MessageContent("markdown", body, mentions, result.attachments()))
                    .messageId();
        } else if (result.outcome() == TurnState.FAILED) {
            // The runtime's error text is the Agent's reply, visible where any reply would be.
            reply = messages.getObject()
                    .appendTurn(
                            owner,
                            conversation,
                            replySeq,
                            turn,
                            row.getTriggerMessageId(),
                            new MessageContent(
                                    "markdown", (String) result.error().get("message"), List.of(), List.of()))
                    .messageId();
        }
        saveThinkingText(row, result);
        String error = result.error() == null ? null : db.json.writeValueAsString(result.error());
        int completed = data.turns()
                .completeAndRelease(
                        conversation,
                        turn,
                        result.outcome(),
                        result.digest(),
                        reply,
                        error,
                        result.model(),
                        records.clock.instant());
        if (completed == 0) {
            throw new ConversationTurns.TurnChanged();
        }
        row.setState(result.outcome());
        row.setStateVersion(row.getStateVersion() + 1);
        row.setError(error);
        row.setReplyMessageId(reply);
        row.setInFlight(false);
        var listener = records.listener();
        afterCommit(() -> {
            listener.updated(row);
            listener.available(agent);
        });
        return acknowledgement(row);
    }

    /** Group replies mention members by ID; the stored body shows their current display names. */
    private String resolveMentions(String body, Map<Long, UserProfile> displayProfiles, List<String> mentions) {
        Matcher matcher = MENTION.matcher(body);
        var replaced = new StringBuilder();
        while (matcher.find()) {
            String user = matcher.group(1);
            // Only members were read, so a profile here is a member's.
            var p = displayProfiles.get(id(user));
            if (p != null) {
                if (!mentions.contains(user)) {
                    mentions.add(user);
                }
                matcher.appendReplacement(
                        replaced, Matcher.quoteReplacement("@" + p.nickname().replaceAll("\\R", " ")));
            } else {
                matcher.appendReplacement(replaced, Matcher.quoteReplacement(matcher.group()));
            }
        }
        matcher.appendTail(replaced);
        return replaced.toString();
    }

    private void validateHandles(AgentTurnDO row, List<String> handles) {
        if (handles.isEmpty()) {
            return;
        }
        var ids = handles.stream().map(ChatValues::id).toList();
        var uploads = new HashMap<Long, AttachmentUploadDO>();
        for (var upload : data.uploads()
                .listByIds(row.getConversationId(), ids.stream().distinct().toList())) {
            uploads.put(upload.getId(), upload);
        }
        for (long id : ids) {
            var upload = uploads.get(id);
            if (upload == null || upload.getUploaderId() != row.getAgentId()) {
                throw fail("ATTACHMENT_UNAVAILABLE");
            }
            if (upload.getTurnId() != null && upload.getTurnId() != row.getTurnId()) {
                throw fail("FORBIDDEN");
            }
        }
    }

    /** One copy per turn, whether or not the turn published a reply. */
    private void saveThinking(AgentTurnDO row, TurnResults.Result result) {
        data.turns().setModel(row.getConversationId(), row.getTurnId(), result.model());
        saveThinkingText(row, result);
    }

    /** The thinking alone; a published result stores its model with the outcome. */
    private void saveThinkingText(AgentTurnDO row, TurnResults.Result result) {
        if (result.thinking() == null) {
            return;
        }
        var thinking = new TurnThinkingDO();
        thinking.setConversationId(row.getConversationId());
        thinking.setTurnId(row.getTurnId());
        thinking.setText((String) result.thinking().get("text"));
        thinking.setTruncated(Boolean.TRUE.equals(result.thinking().get("truncated")));
        thinking.setOriginalBytes(((Number) result.thinking().get("originalBytes")).longValue());
        thinking.setCreatedAt(records.clock.instant());
        data.thinking().upsert(thinking);
    }

    private static Map<String, Object> acknowledgement(AgentTurnDO row) {
        return map(
                "type",
                "resultAck",
                "data",
                map(
                        "turnType",
                        "chat",
                        "conversationId",
                        Long.toString(row.getConversationId()),
                        "turnId",
                        Long.toString(row.getTurnId())));
    }
}
