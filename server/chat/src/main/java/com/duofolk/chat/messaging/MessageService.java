package com.duofolk.chat.messaging;

import com.duofolk.chat.ChatProperties;
import com.duofolk.chat.attachment.AttachmentService;
import com.duofolk.chat.conversation.ConversationSequences;
import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.messaging.dto.MessageContent;
import com.duofolk.chat.messaging.dto.SendMessageRequest;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.entity.SentMemberDO;
import com.duofolk.chat.messaging.mapper.MessageForwardEntryMapper;
import com.duofolk.chat.messaging.mapper.MessageMapper;
import com.duofolk.chat.messaging.mapper.MessageQuoteMapper;
import com.duofolk.chat.messaging.model.GroupStatus;
import com.duofolk.chat.messaging.model.MessageKind;
import com.duofolk.chat.messaging.model.MessageStatus;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.config.DeploymentConfig;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

import static com.duofolk.chat.messaging.ChatValues.digest;
import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.map;

/**
 * Writes user messages and Agent replies (09 section 6.2). The number comes from {@link ConversationSequences}
 * before the write, and one conditional insert checks the sender's membership and the conversation's state at the
 * moment it writes, without locking the conversation row. A send without quotes, attachments or forwarded sources is
 * that one statement, sent together with the read of the members its delivery goes to. A send that only quotes adds
 * its quote rows and sources to the same request, in a transaction the request opens and commits itself. The others
 * write their related rows after it in one transaction, so nothing of a refused message remains. The conversation row's
 * {@code last_seq} and the mention markers follow when the delivery has pushed it ({@link MessageFanout}).
 */
@Service
public class MessageService {
    /** The unique keys of {@code message} a duplicate insert can hit; MySQL names the key in its error. */
    private static final String SEQUENCE_KEY = "uq_message_sequence";

    private static final List<String> REQUEST_KEYS = List.of("uq_message_request", "uq_message_turn");
    /** Conversations whose kind this process has seen; a kind never changes, so the entries never go stale. */
    private static final int KNOWN_KINDS = 100_000;

    public record Committed(long messageId, long seq, Instant sentAt) {}

    /**
     * A turn reply's number was used already because the counter lost recent writes. The caller recovers the
     * counter ({@link ConversationSequences#recover}) and retries its whole transaction with a new number.
     */
    public static final class SequenceTaken extends RuntimeException {
        public SequenceTaken(long conversation, Throwable cause) {
            super("A sequence of conversation " + conversation + " was used already", cause);
        }
    }

    /** A message ready to insert: everything a send reads and checks before it writes. */
    private record Draft(
            ChatActor actor,
            SendMessageRequest request,
            MessageDO row,
            List<Long> quoteIds,
            ConversationMessageView.SentQuotes quotes,
            MessageForwarding.Prepared forward,
            List<Long> mentioned,
            boolean groupOnly,
            boolean quotedWithInsert) {
        long conversation() {
            return row.getConversationId();
        }

        boolean single() {
            return quoteIds.isEmpty()
                    && forward == null
                    && request.content().attachmentIds().isEmpty();
        }
    }

    /**
     * What an insert did. A written message has its quoted sources and the members who see it (null for a turn reply,
     * whose delivery reads them); a refused one may have the error its quotes' check gives.
     */
    private record Written(
            boolean inserted,
            List<ConversationMemberDO> visible,
            ConversationMessageView.SentQuotes quotes,
            ApiException rejected) {
        static Written refused(ApiException rejected) {
            return new Written(false, null, null, rejected);
        }
    }

    private final ConversationStore db;
    private final ChatAccounts accounts;
    private final AttachmentService attachments;
    private final MessageMutations mutations;
    private final MessageMapper messages;
    private final MessageFanout fanout;
    private final MessageQuoteMapper quotes;
    private final MessageForwardEntryMapper forwardEntries;
    private final ConversationSequences sequences;
    private final MeterRegistry metrics;
    /**
     * The groups among the recently used conversations: their sends check the group without reading the
     * conversation row (MessageMapper.xml insertAllowed).
     */
    private final Map<Long, Boolean> groups = Collections.synchronizedMap(new LinkedHashMap<>(1024, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Boolean> eldest) {
            return size() > KNOWN_KINDS;
        }
    });

    private final int maximumText;
    private final int recallSeconds;
    private final int ownerRecallSeconds;

    public MessageService(
            ConversationStore db,
            ChatAccounts accounts,
            AttachmentService attachments,
            MessageMutations mutations,
            MessageMapper messages,
            MessageFanout fanout,
            MessageQuoteMapper quotes,
            MessageForwardEntryMapper forwardEntries,
            ConversationSequences sequences,
            MeterRegistry metrics,
            ChatProperties chat,
            DeploymentConfig deployment) {
        this.db = db;
        this.accounts = accounts;
        this.attachments = attachments;
        this.mutations = mutations;
        this.messages = messages;
        this.fanout = fanout;
        this.quotes = quotes;
        this.forwardEntries = forwardEntries;
        this.sequences = sequences;
        this.metrics = metrics;
        this.maximumText = deployment.maxTextCodePoints();
        this.recallSeconds = chat.recallSeconds();
        this.ownerRecallSeconds = chat.ownerRecallSeconds();
    }

    /** The checks of a send request that need nothing but the request. */
    public void validate(SendMessageRequest request) {
        MessageValidation.validate(request, maximumText, 5);
    }

    /** A number for {@link #appendTurn}, taken before the turn's transaction begins. */
    public long nextSeq(long conversation) {
        return sequences.next(conversation);
    }

    /**
     * Starts taking a send's number without waiting for it, so that a web frame's check travels in the same round
     * trip; pass the result to {@link #send(ChatActor, long, SendMessageRequest, LongSupplier)}.
     */
    public LongSupplier startSeq(long conversation) {
        return sequences.start(conversation);
    }

    /** After {@link SequenceTaken}: raises the counter above the stored numbers, before the caller retries. */
    public void recoverSeq(long conversation) {
        sequences.recover(conversation);
    }

    /** A send over HTTP: the number is taken first, then the message is written. */
    public Committed send(ChatActor actor, long conversation, SendMessageRequest request, boolean skill) {
        if (skill && actor.type() != UserType.AGENT) {
            throw fail("CREDENTIAL_NOT_ALLOWED");
        }
        validate(request);
        return send(actor, conversation, request, sequences.start(conversation));
    }

    /**
     * A send whose number is being taken already, as a web frame takes it together with its check. A repeated
     * request is answered from the message its first attempt stored, also when the conversation stopped accepting
     * messages since, so a client can always confirm what it sent.
     */
    public Committed send(ChatActor actor, long conversation, SendMessageRequest request, LongSupplier seq) {
        validate(request);
        Draft draft;
        try {
            draft = draft(actor, conversation, request, "message", null, null);
        } catch (ApiException rejected) {
            return refused(actor, conversation, request, "message", false, List.of(), false, rejected);
        }
        var row = draft.row();
        Written written;
        try {
            row.setSeq(seq.getAsLong());
            try {
                written = insert(draft, false);
            } catch (DuplicateKeyException duplicate) {
                if (!violated(duplicate, List.of(SEQUENCE_KEY))) {
                    throw duplicate;
                }
                // The counter lost recent writes (09 section 6.3): raise it above what is stored, retry once.
                sequences.recover(conversation);
                row.setSeq(sequences.next(conversation));
                written = insert(draft, false);
            }
            if (!written.inserted()) {
                return refused(draft, false, written.rejected());
            }
        } catch (DuplicateKeyException duplicate) {
            if (!violated(duplicate, REQUEST_KEYS)) {
                throw duplicate;
            }
            var previous = existing(actor, conversation, request, "message");
            if (previous == null) {
                throw duplicate;
            }
            return previous;
        }
        // The row is complete, so its first delivery need not read it back.
        fanout.created(row, written.quotes(), written.visible());
        metrics.counter("chat.messages.written").increment();
        return new Committed(row.getId(), row.getSeq(), row.getSentAt());
    }

    /**
     * An Agent's reply, written in the turn's transaction with the number its caller took before that transaction
     * began. It locks nothing and does not touch Valkey; a number that was used already throws
     * {@link SequenceTaken}, which ends the transaction.
     */
    public Committed appendTurn(
            ChatActor actor, long conversation, long seq, long turn, long trigger, MessageContent content) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Turn reply requires its owning transaction");
        }
        if (actor.type() != UserType.AGENT) {
            throw fail("CREDENTIAL_NOT_ALLOWED");
        }
        var request = new SendMessageRequest(Long.toString(turn), Instant.parse("2000-01-01T00:00:00Z"), content);
        MessageValidation.validateContent(content, maximumText, 6);
        Draft draft;
        try {
            draft = draft(actor, conversation, request, "turnReply", turn, trigger);
        } catch (ApiException rejected) {
            return refused(actor, conversation, request, "turnReply", true, List.of(), false, rejected);
        }
        draft.row().setSeq(seq);
        try {
            if (!insert(draft, true).inserted()) {
                return refused(draft, true, null);
            }
        } catch (DuplicateKeyException duplicate) {
            if (violated(duplicate, List.of(SEQUENCE_KEY))) {
                throw new SequenceTaken(conversation, duplicate);
            }
            var previous =
                    violated(duplicate, REQUEST_KEYS) ? existing(actor, conversation, request, "turnReply") : null;
            if (previous == null) {
                throw duplicate;
            }
            return previous;
        }
        // The row is complete, so the reply's first delivery need not read it back.
        fanout.created(draft.row(), draft.quotes(), null);
        ChatValues.afterCommit(() -> metrics.counter("chat.messages.written").increment());
        return new Committed(draft.row().getId(), seq, draft.row().getSentAt());
    }

    /** Reads the quoted and forwarded sources and builds the row; checks what the request alone decides. */
    private Draft draft(
            ChatActor actor, long conversation, SendMessageRequest request, String operation, Long turn, Long trigger) {
        Instant now = Instant.now();
        if (turn == null
                && (request.requestCreatedAt().isBefore(now.minusSeconds(86400))
                        || request.requestCreatedAt().isAfter(now.plusSeconds(300)))) {
            throw fail("REQUEST_EXPIRED");
        }
        var content = request.content();
        if (content.mentions().contains("all") && content.mentions().size() != 1) {
            throw fail("INVALID_ARGUMENT");
        }
        if (content.mentions().contains("all") && actor.type() != UserType.HUMAN) {
            throw fail("MENTION_ALL_NOT_ALLOWED");
        }
        var mentioned = content.mentions().stream()
                .filter(mention -> !mention.equals("all"))
                .map(ChatValues::id)
                .toList();
        var quoteIds = content.quotes().stream().map(ChatValues::id).toList();
        // A send that only quotes checks and reads its sources in its insert's request.
        boolean quotedWithInsert = !quoteIds.isEmpty()
                && turn == null
                && content.attachmentIds().isEmpty()
                && content.forward() == null
                && !TransactionSynchronizationManager.isActualTransactionActive();
        var sentQuotes = ConversationMessageView.SentQuotes.NONE;
        if (!quoteIds.isEmpty() && !quotedWithInsert) {
            var sources = messages.listQuotableBy(conversation, quoteIds, actor.id(), db.messageCutoff());
            if (sources.size() != quoteIds.size()) {
                throw fail("NOT_FOUND");
            }
            sentQuotes = new ConversationMessageView.SentQuotes(quoteIds, sources);
        }
        MessageForwarding.Prepared forward = null;
        if (content.forward() != null) {
            forward = forwarding().prepare(actor, content, maximumText, db.messageCutoff());
        }
        var stored = forward == null
                ? map(
                        "format",
                        "markdown",
                        "text",
                        content.text(),
                        "mentions",
                        content.mentions(),
                        "attachments",
                        List.of())
                : forward.content();
        var row = new MessageDO();
        row.setConversationId(conversation);
        row.setId(db.ids.nextId());
        row.setKind(MessageKind.USER);
        row.setSenderId(actor.id());
        row.setSenderType(actor.type());
        row.setContent(db.json.writeValueAsString(stored));
        row.setMentions(db.json.writeValueAsString(content.mentions()));
        row.setRequestKind(operation);
        row.setClientRequestId(request.clientRequestId());
        row.setRequestDigest(digest(db.json.writeValueAsString(request)));
        row.setTurnId(turn);
        row.setTriggerMessageId(trigger);
        row.setSentAt(now);
        row.setStatus(MessageStatus.NORMAL);
        row.setMessageVersion(1);
        // quote_message_id keeps the first source for readers that predate message_quote.
        row.setQuoteMessageId(quoteIds.isEmpty() ? null : quoteIds.getFirst());
        return new Draft(
                actor,
                request,
                row,
                quoteIds,
                sentQuotes,
                forward,
                mentioned,
                !content.mentions().isEmpty(),
                quotedWithInsert);
    }

    private MessageForwarding forwarding() {
        return new MessageForwarding(messages, forwardEntries, accounts, attachments, db.json);
    }

    /**
     * Writes the draft, unless its conditions refuse it. A send that only quotes is one request
     * ({@link #insertQuoting}); a send with other related rows writes them after the message in one transaction, so
     * a refused message leaves none of them; inside a turn's transaction they join it.
     */
    private Written insert(Draft draft, boolean reply) {
        if (draft.quotedWithInsert()) {
            return insertQuoting(draft);
        }
        if (draft.single() || TransactionSynchronizationManager.isActualTransactionActive()) {
            return insertWithRelated(draft, reply);
        }
        return db.transactions().execute(status -> insertWithRelated(draft, reply));
    }

    /**
     * The message, its quote rows and the read of its sources and receivers in one request, which opens and commits
     * its own transaction (MessageMapper.xml insertQuoting). It runs on one connection so that a statement failing
     * part-way, such as a duplicate key, is rolled back there before the connection returns to the pool.
     */
    @SuppressWarnings("unchecked")
    private Written insertQuoting(Draft draft) {
        var row = draft.row();
        long conversation = draft.conversation();
        boolean knownGroup = Boolean.TRUE.equals(groups.get(conversation));
        return db.oneConnection().execute(status -> {
            List<List<?>> results;
            try {
                results = messages.insertQuoting(
                        row, draft.groupOnly(), draft.mentioned(), knownGroup, draft.quoteIds(), db.messageCutoff());
            } catch (RuntimeException failure) {
                rollBack(failure);
                throw failure;
            }
            var sources = (List<MessageDO>) results.get(1);
            var written = written(
                    conversation,
                    (List<SentMemberDO>) results.get(0),
                    new ConversationMessageView.SentQuotes(draft.quoteIds(), sources));
            if (!written.inserted() && sources.size() != draft.quoteIds().size()) {
                // The sources were read as the insert checked them: a missing one refused it.
                return Written.refused(fail("NOT_FOUND"));
            }
            return written;
        });
    }

    private void rollBack(RuntimeException failure) {
        try {
            messages.rollBack();
        } catch (RuntimeException broken) {
            // The connection is gone, and the server rolls back a connection's transaction when it closes.
            failure.addSuppressed(broken);
        }
    }

    /** The receivers an insert read with it, or a refusal; remembers whether the conversation is a group. */
    private Written written(long conversation, List<SentMemberDO> sent, ConversationMessageView.SentQuotes quotes) {
        if (sent.isEmpty() || sent.getFirst().getInserted() == 0) {
            return Written.refused(null);
        }
        groups.put(conversation, sent.getFirst().getConversationKind() == ConversationKind.GROUP);
        return new Written(
                true,
                sent.stream()
                        .filter(SentMemberDO::hasMember)
                        .<ConversationMemberDO>map(member -> member)
                        .toList(),
                quotes,
                null);
    }

    private Written insertWithRelated(Draft draft, boolean reply) {
        var row = draft.row();
        Written written;
        if (reply) {
            if (messages.insertIfAllowed(row, true, draft.groupOnly(), draft.mentioned()) == 0) {
                return Written.refused(null);
            }
            written = new Written(true, null, draft.quotes(), null);
        } else {
            long conversation = draft.conversation();
            var sent = messages.insertReadingMembers(
                    row, false, draft.groupOnly(), draft.mentioned(), Boolean.TRUE.equals(groups.get(conversation)));
            written = written(conversation, sent, draft.quotes());
            if (!written.inserted()) {
                return written;
            }
        }
        long conversation = draft.conversation();
        if (!draft.quoteIds().isEmpty()) {
            quotes.insertQuotes(conversation, row.getId(), draft.quoteIds());
        }
        LinkedHashMap<String, Object> content = null;
        var handles = draft.request().content().attachmentIds();
        if (!handles.isEmpty()) {
            var refs = attachments.bindAll(conversation, draft.actor(), row.getId(), handles, row.getTurnId());
            content = new LinkedHashMap<>(contentOf(row));
            content.put("attachments", refs);
        }
        if (draft.forward() != null) {
            var forwarded = forwarding().bind(draft.forward(), conversation, row.getId());
            content = forwarded == null ? null : new LinkedHashMap<>(forwarded);
        }
        if (content != null) {
            row.setContent(db.json.writeValueAsString(content));
            messages.updateContent(conversation, row.getId(), row.getContent());
        }
        return written;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> contentOf(MessageDO row) {
        return db.json.readValue(row.getContent(), Map.class);
    }

    private Committed refused(Draft draft, boolean reply, ApiException rejected) {
        return refused(
                draft.actor(),
                draft.conversation(),
                draft.request(),
                draft.row().getRequestKind(),
                reply,
                draft.mentioned(),
                draft.groupOnly(),
                rejected);
    }

    /**
     * Answers a send that its own checks or its insert refused, with one statement on this path only: the message
     * an earlier attempt of the same request stored, or the first condition that fails, or {@code rejected}.
     */
    private Committed refused(
            ChatActor actor,
            long conversation,
            SendMessageRequest request,
            String operation,
            boolean reply,
            List<Long> mentioned,
            boolean groupOnly,
            ApiException rejected) {
        var check = messages.selectSendCheck(conversation, actor.id(), operation, request.clientRequestId(), mentioned);
        if (check.getRetainedId() != null) {
            if (!digest(db.json.writeValueAsString(request)).equals(check.getRetainedDigest())) {
                throw fail("IDEMPOTENCY_CONFLICT");
            }
            return new Committed(check.getRetainedId(), check.getRetainedSeq(), check.getRetainedSentAt());
        }
        if (check.getKind() == null) {
            throw fail("NOT_FOUND");
        }
        if (!check.isMember()) {
            throw fail("NOT_MEMBER");
        }
        if (check.getKind() == ConversationKind.DIRECT && !check.isRelationshipActive()) {
            throw fail("NOT_FRIENDS");
        }
        // A deactivated account's direct conversations stay readable but take no new messages.
        if (check.isPeerDeactivated()) {
            throw fail("USER_DEACTIVATED");
        }
        if (check.getKind() == ConversationKind.SYSTEM && !reply
                || check.getKind() == ConversationKind.GROUP && check.getGroupStatus() != GroupStatus.ACTIVE) {
            throw fail("FORBIDDEN");
        }
        if (rejected != null) {
            throw rejected;
        }
        if (groupOnly && check.getKind() != ConversationKind.GROUP) {
            throw fail("INVALID_ARGUMENT");
        }
        if (check.getMentionedMembers() != mentioned.size()) {
            throw fail("NOT_FOUND");
        }
        // Every condition holds now: a membership or status change crossed the insert. The client may retry.
        throw fail("UNAVAILABLE");
    }

    /** The receipt of a request this sender already committed, or null; a different body is a conflict. */
    private Committed existing(ChatActor actor, long conversation, SendMessageRequest request, String operation) {
        var retained = messages.selectRetainedRequest(conversation, actor.id(), operation, request.clientRequestId());
        if (retained == null) {
            return null;
        }
        if (!digest(db.json.writeValueAsString(request)).equals(retained.getRequestDigest())) {
            throw fail("IDEMPOTENCY_CONFLICT");
        }
        return new Committed(retained.getId(), retained.getSeq(), retained.getSentAt());
    }

    /** Whether the duplicate hit one of these unique keys of {@code message}. */
    private static boolean violated(DuplicateKeyException duplicate, List<String> keys) {
        String message = String.valueOf(duplicate.getMostSpecificCause().getMessage());
        return keys.stream().anyMatch(key -> message.contains("." + key + "'") || message.endsWith("'" + key + "'"));
    }

    public void recall(ChatActor actor, long conversation, long message) {
        mutations.recall(actor, conversation, message, recallSeconds, ownerRecallSeconds);
    }

    public void delete(ChatActor actor, long conversation, long message) {
        mutations.delete(actor, conversation, message);
    }
}
