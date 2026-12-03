package com.duofolk.chat.messaging;

import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.conversation.mapper.ConversationMemberMapper;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.mapper.MessageDeletionMapper;
import com.duofolk.chat.messaging.mapper.MessageMapper;
import com.duofolk.chat.messaging.model.MessageKind;
import com.duofolk.chat.messaging.model.MessageStatus;
import com.duofolk.chat.messaging.model.RowKey;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.data.SnowflakeIdGenerator;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/**
 * Delivers a committed message to its human members right after the commit, on a background thread: one view of
 * the message, one change stream append for every receiver and one push per replica, then one round trip that marks
 * it delivered, moves the conversation up and queues its search index task. {@code fanout_state} stays 0 until that
 * last round trip, so {@link #scan()} repeats a delivery that a crash or an outage interrupted; receivers merge a
 * repeated event by message ID and version.
 */
@Service
public class MessageFanout implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(MessageFanout.class);
    /** A delivery younger than this may still be running on the replica that committed it. */
    private static final long SCAN_AGE_MILLIS = 5_000;

    private final ConversationStore db;
    private final MessageMapper messages;
    private final ConversationMemberMapper members;
    private final MessageDeletionMapper deletions;
    private final ConversationMessageView view;
    private final ConversationMessageRenderer renderer;
    private final Inbox inbox;
    /** Lazy: the turns reply through the message service, which delivers through this class. */
    private final ObjectProvider<TurnBridge> turns;
    /** Lazy: the queries render messages through views that deliver through this class. */
    private final ObjectProvider<ConversationQueries> queries;

    private final MeterRegistry metrics;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

    public MessageFanout(
            ConversationStore db,
            MessageMapper messages,
            ConversationMemberMapper members,
            MessageDeletionMapper deletions,
            ConversationMessageView view,
            ConversationMessageRenderer renderer,
            Inbox inbox,
            ObjectProvider<TurnBridge> turns,
            ObjectProvider<ConversationQueries> queries,
            MeterRegistry metrics) {
        this.db = db;
        this.messages = messages;
        this.members = members;
        this.deletions = deletions;
        this.view = view;
        this.renderer = renderer;
        this.inbox = inbox;
        this.turns = turns;
        this.queries = queries;
        this.metrics = metrics;
    }

    /** Called in the transaction that wrote or changed the message; delivery starts once it commits. */
    public void changed(long conversation, long message) {
        ChatValues.afterCommit(() -> workers.execute(() -> deliver(conversation, message)));
    }

    /**
     * Messages of one conversation that one operation changed, such as a recalled message and those that quote it,
     * delivered together once it commits; see {@link #deliverChanged}.
     */
    public void changedAll(long conversation, List<Long> changed) {
        ChatValues.afterCommit(() -> workers.execute(() -> deliverChanged(conversation, changed)));
    }

    /**
     * Delivers changed messages now, on the calling thread, with the same statements however many there are: one
     * read each of the rows, their members and the members' deletions, one render of them all, one change stream
     * round trip, then their search index tasks and one statement that marks them delivered. A message that is new
     * or may still start Agent turns is delivered on its own, as {@link #deliver(long, long)} does.
     */
    public void deliverChanged(long conversation, List<Long> changed) {
        try {
            var rows = new ArrayList<>(messages.listByIds(conversation, changed));
            if (rows.isEmpty()) {
                return;
            }
            rows.sort(Comparator.comparingLong(MessageDO::getSeq));
            var visible =
                    members.listVisibleMembers(conversation, rows.getLast().getSeq());
            var together = new ArrayList<MessageDO>();
            var alone = new ArrayList<MessageDO>();
            for (var row : rows) {
                boolean own = row.getMessageVersion() == 1
                        || row.getFanoutState() == 0
                                && row.getStatus() == MessageStatus.NORMAL
                                && mayTrigger(row, visibleAt(visible, row));
                (own ? alone : together).add(row);
            }
            if (!together.isEmpty()) {
                var events = changedEvents(conversation, together, visible);
                if (!events.isEmpty()) {
                    inbox.append(events);
                }
                db.indexAll(conversation, together);
                messages.markAllFannedOut(conversation, together);
                metrics.counter("chat.fanout.delivered").increment(together.size());
            }
            // Each may start Agent turns, which take a transaction per message; their members are read already.
            alone.forEach(row -> deliver(
                    conversation, row.getId(), null, ConversationMessageView.SentQuotes.NONE, visibleAt(visible, row)));
        } catch (RuntimeException failure) {
            // A recalled message keeps fanout_state 0 until this marks it, so the scan repeats its delivery.
            LOG.warn(
                    "Delivery of {} changed messages in conversation {} will be retried",
                    changed.size(),
                    conversation,
                    failure);
            metrics.counter("chat.fanout.failures").increment();
        }
    }

    /** The update events of changed messages for the people who can still see each of them. */
    private List<Inbox.Event> changedEvents(
            long conversation, List<MessageDO> rows, List<ConversationMemberDO> visible) {
        var people =
                visible.stream().filter(m -> m.getUserType() == UserType.HUMAN).toList();
        if (people.isEmpty()) {
            return List.of();
        }
        var ids = people.stream().map(ConversationMemberDO::getUserId).toList();
        var hidden = new HashSet<List<Long>>();
        for (var deletion : deletions.listDeletions(
                conversation, ids, rows.stream().map(MessageDO::getId).toList())) {
            hidden.add(List.of(deletion.getUserId(), deletion.getMessageId()));
        }
        var shared = renderer.shared(rows);
        var quotes = view.quotes(conversation, rows, ids);
        var events = new ArrayList<Inbox.Event>();
        for (var row : rows) {
            var message = shared.get(new RowKey(conversation, row.getId()));
            if (message == null) {
                continue;
            }
            var quoted = quotes.getOrDefault(row.getId(), ConversationMessageView.Quotes.NONE);
            for (var member : people) {
                long user = member.getUserId();
                if (member.getVisibleFromSeq() > row.getSeq() || hidden.contains(List.of(user, row.getId()))) {
                    continue;
                }
                var stored = new LinkedHashMap<String, Object>();
                stored.put("kind", "messageUpdated");
                stored.put("conversationId", Long.toString(conversation));
                stored.put("messageId", Long.toString(row.getId()));
                events.add(
                        new Inbox.Event(user, stored, Map.of("message", personal(message, user, quoted.of(member)))));
            }
        }
        return events;
    }

    /**
     * A message just inserted by a send, as the row the transaction wrote together with the quoted sources it read.
     * Its first delivery uses them instead of reading them back and skips what a new message cannot have yet
     * (deletions, reactions, turns). {@code visible} are the members who see it, read with the insert; null when the
     * delivery is to read them.
     */
    public void created(MessageDO row, ConversationMessageView.SentQuotes quotes, List<ConversationMemberDO> visible) {
        ChatValues.afterCommit(
                () -> workers.execute(() -> deliver(row.getConversationId(), row.getId(), row, quotes, visible)));
    }

    /**
     * The system messages one operation just wrote in one conversation, delivered together once it commits: one
     * read of the rows and the members, one change stream round trip for every receiver of every message, and one
     * statement each to mark them delivered.
     */
    public void createdNotices(long conversation, List<Long> notices) {
        ChatValues.afterCommit(() -> workers.execute(() -> deliverNotices(conversation, notices)));
    }

    /** Delivers new system messages now, on the calling thread; see {@link #createdNotices}. */
    public void deliverNotices(long conversation, List<Long> notices) {
        try {
            var rows = new ArrayList<>(messages.listByIds(conversation, notices));
            if (rows.isEmpty()) {
                return;
            }
            rows.sort(Comparator.comparingLong(MessageDO::getSeq));
            if (rows.stream().anyMatch(row -> row.getKind() != MessageKind.SYSTEM || row.getFanoutState() != 0)) {
                rows.forEach(row -> deliver(conversation, row.getId()));
                return;
            }
            var top = rows.getLast();
            var visible = members.listVisibleMembers(conversation, top.getSeq());
            var triggering = rows.stream()
                    .filter(row -> mayTrigger(row, visibleAt(visible, row)))
                    .toList();
            var agents = triggering.isEmpty()
                    ? List.<Long>of()
                    : visible.stream()
                            .filter(m -> m.getUserType() != UserType.HUMAN)
                            .map(ConversationMemberDO::getUserId)
                            .toList();
            var afterPush = new ArrayList<Runnable>();
            var records = inbox.append(noticeEvents(conversation, rows, visible, afterPush), agents);
            afterPush.forEach(Runnable::run);
            for (var row : triggering) {
                var at = visibleAt(visible, row);
                var accounts = turns.getObject().prepare(conversation, at, records);
                db.transactions()
                        .executeWithoutResult(status -> turns.getObject().fanout(conversation, row, at, accounts));
            }
            db.indexAll(conversation, rows);
            messages.markAllFannedOut(conversation, rows);
            metrics.counter("chat.fanout.delivered").increment(rows.size());
        } catch (RuntimeException failure) {
            // fanout_state stays 0, so the scan repeats these deliveries one by one.
            LOG.warn(
                    "Delivery of {} notices in conversation {} will be retried", notices.size(), conversation, failure);
            metrics.counter("chat.fanout.failures").increment();
        }
    }

    private static List<ConversationMemberDO> visibleAt(List<ConversationMemberDO> members, MessageDO row) {
        return members.stream()
                .filter(m -> m.getVisibleFromSeq() <= row.getSeq())
                .toList();
    }

    /**
     * The events of new notices: nothing can have been deleted, reacted to or quoted yet, so they are rendered from
     * the rows alone. A member who sees the conversation from one of them on gets their summary with it, all of
     * them read in one batch.
     */
    private List<Inbox.Event> noticeEvents(
            long conversation, List<MessageDO> rows, List<ConversationMemberDO> visible, List<Runnable> afterPush) {
        var first = new LinkedHashMap<Long, Long>();
        for (var member : visible) {
            if (member.getUserType() == UserType.HUMAN
                    && rows.stream().anyMatch(row -> row.getSeq() == member.getVisibleFromSeq())) {
                first.put(member.getUserId(), member.getVisibleFromSeq());
            }
        }
        var top = rows.getLast();
        Map<Long, Map<String, Object>> summaries = Map.of();
        var reader = queries.getIfAvailable();
        if (!first.isEmpty() && reader != null) {
            try {
                summaries = reader.summariesFor(conversation, first.keySet(), top, Set.of(), afterPush::add);
            } catch (RuntimeException failure) {
                LOG.warn("Notices in conversation {} go out without the new members' summaries", conversation, failure);
            }
        }
        var events = new ArrayList<Inbox.Event>();
        for (var row : rows) {
            var shared = renderer.shared(row, true);
            if (shared == null) {
                continue;
            }
            for (var member : visible) {
                long user = member.getUserId();
                if (member.getUserType() != UserType.HUMAN || member.getVisibleFromSeq() > row.getSeq()) {
                    continue;
                }
                var stored = new LinkedHashMap<String, Object>();
                stored.put("kind", "messageCreated");
                stored.put("conversationId", Long.toString(conversation));
                stored.put("messageId", Long.toString(row.getId()));
                var message = personal(shared, user, List.of());
                var summary = Long.valueOf(row.getSeq()).equals(first.get(user)) ? summaries.get(user) : null;
                events.add(new Inbox.Event(
                        user,
                        stored,
                        summary == null
                                ? Map.of("message", message)
                                : Map.of("message", message, "conversation", summary)));
            }
        }
        return events;
    }

    /** The notices of a system conversation that start Agent turns; mirrors the turn triggers. */
    private static final Set<String> TRIGGERING_NOTICES = Set.of("friendRequestCreated", "adminWarning");

    /**
     * Whether the message can start a turn of a visible Agent, decided from the rows already read, so that the turn
     * transaction (it locks the conversation) is not opened for nothing. Errs towards yes: the turn triggers decide.
     * A group starts turns only for mentioned Agents; a direct conversation has exactly two visible members.
     */
    private boolean mayTrigger(MessageDO row, List<ConversationMemberDO> visible) {
        long sender = row.getSenderId() == null ? 0 : row.getSenderId();
        var candidates = visible.stream()
                .filter(m -> m.getUserType() != UserType.HUMAN && m.getUserId() != sender)
                .map(m -> Long.toString(m.getUserId()))
                .collect(Collectors.toSet());
        if (candidates.isEmpty()) {
            return false;
        }
        if (row.getKind() == MessageKind.SYSTEM) {
            var content = db.json.readTree(Objects.toString(row.getContent(), "{}"));
            return TRIGGERING_NOTICES.contains(content.path("type").asText());
        }
        var mentions = new HashSet<String>();
        db.json.readTree(Objects.toString(row.getMentions(), "[]")).forEach(mention -> mentions.add(mention.asText()));
        if (mentions.isEmpty()) {
            return visible.size() == 2;
        }
        return mentions.contains("all") && row.getSenderType() == UserType.HUMAN
                || mentions.stream().anyMatch(candidates::contains);
    }

    /** Repeats unfinished deliveries; one replica at a time runs it (ChatMaintenance), a repeat is harmless. */
    public void scan() {
        long before = SnowflakeIdGenerator.lowestIdAt(System.currentTimeMillis() - SCAN_AGE_MILLIS);
        for (var pending : messages.listUndelivered(before, 100)) {
            deliver(pending.getConversationId(), pending.getId());
        }
    }

    /** Delivers now, on the calling thread; {@link #changed} schedules this after the commit. */
    public void deliver(long conversation, long message) {
        deliver(conversation, message, null, ConversationMessageView.SentQuotes.NONE, null);
    }

    /**
     * {@code created} is the committed row of a new message on its first delivery, otherwise null; {@code visible}
     * the members who see it when the send read them, otherwise null.
     */
    protected void deliver(
            long conversation,
            long message,
            MessageDO created,
            ConversationMessageView.SentQuotes sent,
            List<ConversationMemberDO> visible) {
        try {
            var row = created != null ? created : messages.selectMessage(conversation, message);
            if (row == null) {
                return;
            }
            if (visible == null) {
                visible = members.listVisibleMembers(conversation, row.getSeq());
            }
            var receivers = visible;
            var agents =
                    row.getFanoutState() == 0 && row.getStatus() == MessageStatus.NORMAL && mayTrigger(row, visible)
                            ? visible.stream()
                                    .filter(m -> m.getUserType() != UserType.HUMAN)
                                    .map(ConversationMemberDO::getUserId)
                                    .toList()
                            : List.<Long>of();
            // The Agents' account records come back with the change stream appends, in the same round trip.
            var afterPush = new ArrayList<Runnable>();
            var records = inbox.append(events(conversation, row, visible, created != null, sent, afterPush), agents);
            afterPush.forEach(Runnable::run);
            if (!agents.isEmpty()) {
                // People see the message first; the Agents it addresses get their turns right after.
                var accounts = turns.getObject().prepare(conversation, visible, records);
                db.transactions()
                        .executeWithoutResult(
                                status -> turns.getObject().fanout(conversation, row, receivers, accounts));
            }
            // Not before the turns: the Agents' wakeups do not wait for it.
            markDelivered(row);
            metrics.counter("chat.fanout.delivered").increment();
        } catch (RuntimeException failure) {
            // fanout_state stays 0, so the scan repeats this delivery.
            LOG.warn("Delivery of message {} in conversation {} will be retried", message, conversation, failure);
            metrics.counter("chat.fanout.failures").increment();
        }
    }

    /**
     * One round trip once the receivers have the message. A new message also moves the conversation up and raises
     * its @all and the mentioned members' markers (09 section 6.2 rule 3: after the receipt, without a transaction),
     * and its sender has read what they wrote; their tabs advance on the event itself.
     */
    private void markDelivered(MessageDO row) {
        boolean fresh = row.getMessageVersion() == 1;
        boolean mentionAll = false;
        var mentioned = new ArrayList<Long>();
        if (fresh) {
            for (var mention : db.json.readTree(Objects.toString(row.getMentions(), "[]"))) {
                if (mention.asText().equals("all")) {
                    mentionAll = true;
                } else if (!mention.asText().equals(String.valueOf(row.getSenderId()))) {
                    mentioned.add(Long.parseLong(mention.asText()));
                }
            }
        }
        messages.markDelivered(
                row.getConversationId(),
                row.getId(),
                row.getMessageVersion(),
                row.getSeq(),
                fresh,
                mentionAll,
                fresh && row.getSenderType() == UserType.HUMAN ? row.getSenderId() : null,
                mentioned,
                row.getStatus() == MessageStatus.NORMAL ? row.getSentAt() : null);
    }

    /** {@code afterPush} collects cache fills that need not delay the events. */
    private List<Inbox.Event> events(
            long conversation,
            MessageDO row,
            List<ConversationMemberDO> visible,
            boolean fresh,
            ConversationMessageView.SentQuotes sent,
            List<Runnable> afterPush) {
        // A new message has no deletions yet; a repeat, recall or edit goes to those who can still see it.
        boolean created = row.getMessageVersion() == 1;
        var hidden = fresh ? Set.<Long>of() : new HashSet<>(deletions.listUsers(conversation, row.getId()));
        var receivers = new ArrayList<ConversationMemberDO>();
        for (var member : visible) {
            if (member.getUserType() == UserType.HUMAN && !hidden.contains(member.getUserId())) {
                receivers.add(member);
            }
        }
        // Everything but the quotes and the "mine" of each reaction is the same for every receiver.
        var shared = renderer.shared(row, fresh);
        if (shared == null || receivers.isEmpty()) {
            return List.of();
        }
        var quotes = view.quotes(
                conversation,
                row,
                fresh,
                receivers.stream().map(ConversationMemberDO::getUserId).toList(),
                sent);
        String kind = created ? "messageCreated" : "messageUpdated";
        var summaries = created
                ? firstSummaries(conversation, row, receivers, hidden, afterPush)
                : Map.<Long, Map<String, Object>>of();
        var events = new ArrayList<Inbox.Event>();
        for (var member : receivers) {
            long user = member.getUserId();
            var message = personal(shared, user, quotes.of(member));
            var stored = new LinkedHashMap<String, Object>();
            stored.put("kind", kind);
            stored.put("conversationId", Long.toString(conversation));
            stored.put("messageId", Long.toString(row.getId()));
            boolean own = row.getSenderId() != null && row.getSenderId() == user;
            if (created && own && "message".equals(row.getRequestKind())) {
                stored.put("clientRequestId", row.getClientRequestId());
            }
            var summary = summaries.get(user);
            events.add(new Inbox.Event(
                    user,
                    stored,
                    summary == null
                            ? Map.of("message", message)
                            : Map.of("message", message, "conversation", summary)));
        }
        return events;
    }

    /**
     * The summaries for the receivers who see this conversation from this message on, so their lists add it without
     * asking. Read in one batch; without them the clients load the summary themselves, so a failure only logs.
     */
    private Map<Long, Map<String, Object>> firstSummaries(
            long conversation,
            MessageDO row,
            List<ConversationMemberDO> receivers,
            Set<Long> deleters,
            List<Runnable> afterPush) {
        var first = receivers.stream()
                .filter(m -> m.getVisibleFromSeq() == row.getSeq())
                .map(ConversationMemberDO::getUserId)
                .toList();
        var reader = queries.getIfAvailable();
        if (first.isEmpty() || reader == null) {
            return Map.of();
        }
        try {
            return reader.summariesFor(conversation, first, row, deleters, afterPush::add);
        } catch (RuntimeException failure) {
            LOG.warn(
                    "Message {} in conversation {} goes out without the new members' summaries",
                    row.getId(),
                    conversation,
                    failure);
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> personal(
            Map<String, Object> shared, long viewer, List<Map<String, Object>> quotes) {
        var copy = new LinkedHashMap<>(shared);
        if (!quotes.isEmpty()) {
            copy.put("quotes", quotes);
            copy.put("quote", quotes.getFirst());
        }
        if (shared.get("reactions") instanceof List<?> reactions) {
            var mine = new ArrayList<Map<String, Object>>();
            for (var reaction : reactions) {
                var value = new LinkedHashMap<>((Map<String, Object>) reaction);
                value.put("mine", new HashSet<>((List<String>) value.get("userIds")).contains(Long.toString(viewer)));
                mine.add(value);
            }
            copy.put("reactions", mine);
        }
        return copy;
    }

    @Override
    public void close() {
        workers.close();
    }
}
