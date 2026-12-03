package com.duofolk.chat.search;

import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.messaging.ChatAccounts;
import com.duofolk.chat.messaging.ChatActor;
import com.duofolk.chat.messaging.ConversationQueries;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.entity.MessageIndexTaskDO;
import com.duofolk.chat.messaging.mapper.MessageIndexTaskMapper;
import com.duofolk.chat.messaging.mapper.MessageMapper;
import com.duofolk.chat.messaging.model.MessageKind;
import com.duofolk.chat.messaging.model.MessageStatus;
import com.duofolk.chat.messaging.model.RowKey;
import com.duofolk.chat.search.mapper.MessageSearchRebuildMapper;
import com.duofolk.chat.search.mapper.MessageSearchSyncMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static com.duofolk.chat.messaging.ChatValues.digest;
import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;
import static com.duofolk.chat.messaging.ChatValues.text;

@Service
public class MessageSearch {
    private static final Logger LOG = LoggerFactory.getLogger(MessageSearch.class);
    private final ConversationStore db;
    private final MessageSearchIndex index;
    private final ConversationQueries queries;
    private final ChatAccounts accounts;
    private final MessageIndexTaskMapper tasks;
    private final MessageSearchRebuildMapper rebuilds;
    private final MessageMapper messages;
    private final MessageSearchSyncMapper sync;
    /** The highest watermark seen for each index; one going back means the index was restored meanwhile. */
    private final Map<String, Instant> seen = new ConcurrentHashMap<>();
    /** The retained monthly indices found by the last rebuild check; every written batch raises their watermarks. */
    private volatile List<String> live = List.of();
    /**
     * The retained months with messages and the month they were read in. A full scan of the messages, so it is read
     * again only in a new month, while rebuilding, or when a message of a month it lacks is indexed.
     */
    private volatile List<YearMonth> months;

    private volatile YearMonth monthsReadIn;

    private volatile boolean compared;
    private volatile boolean stopping;

    public MessageSearch(
            ConversationStore db,
            MessageSearchIndex index,
            ConversationQueries queries,
            ChatAccounts accounts,
            MessageIndexTaskMapper tasks,
            MessageSearchRebuildMapper rebuilds,
            MessageMapper messages,
            MessageSearchSyncMapper sync) {
        this.db = db;
        this.index = index;
        this.queries = queries;
        this.accounts = accounts;
        this.tasks = tasks;
        this.rebuilds = rebuilds;
        this.messages = messages;
        this.sync = sync;
    }

    /**
     * How far before a watermark a catch-up starts. It covers index writes still in flight when the index was
     * backed up, and tasks that read the clock before a write that committed later.
     */
    static final Duration CATCH_UP_OVERLAP = Duration.ofMinutes(10);
    /** Tasks are looked for this long before their month starts, because send times come from another clock. */
    private static final Duration CLOCK_ALLOWANCE = Duration.ofDays(1);

    private static final int CATCH_UP_PAGE = 500;
    /** What {@link #seen} records for an index without a watermark. */
    private static final Instant NO_WATERMARK = Instant.MIN;

    /** A task written in this run, with the version written; the task's own version anchors the watermark. */
    private record Written(MessageIndexTaskDO task, long version) {}

    /**
     * Writes one page of due index tasks: their messages, attachment names and viewers each read with one
     * statement, the documents in one bulk request, then the tasks completed with one statement (09 section 5.4).
     */
    public void synchronize() {
        rebuild();
        var due = stopping ? List.<MessageIndexTaskDO>of() : tasks.listDue(100);
        complete(write(due));
        cleanExpiredIndices();
    }

    /** Returns the tasks written, or with nothing left to write; those that failed are retried later. */
    private List<Written> write(List<MessageIndexTaskDO> due) {
        if (due.isEmpty()) {
            return List.of();
        }
        var keys = due.stream()
                .map(task -> new RowKey(task.getConversationId(), task.getMessageId()))
                .toList();
        var rows = new HashMap<RowKey, MessageDO>();
        for (var row : sync.listMessages(keys)) {
            rows.put(new RowKey(row.getConversationId(), row.getId()), row);
        }
        Instant cutoff = db.messageCutoff();
        var searchable = new ArrayList<RowKey>();
        for (var task : due) {
            var key = new RowKey(task.getConversationId(), task.getMessageId());
            var row = rows.get(key);
            if (row != null
                    && row.getStatus() == MessageStatus.NORMAL
                    && row.getKind() == MessageKind.USER
                    && task.getSentAt().isAfter(cutoff)) {
                searchable.add(key);
            }
        }
        var names = new HashMap<RowKey, List<String>>();
        if (!searchable.isEmpty()) {
            for (var file : sync.listAttachmentNames(searchable)) {
                names.computeIfAbsent(new RowKey(file.getConversationId(), file.getMessageId()), k -> new ArrayList<>())
                        .add(file.getName());
            }
        }
        var members = new HashMap<Long, List<ConversationMemberDO>>();
        var conversations = new LinkedHashSet<Long>();
        rows.keySet().forEach(key -> conversations.add(key.getConversationId()));
        if (!conversations.isEmpty()) {
            for (var member : sync.listViewers(conversations)) {
                members.computeIfAbsent(member.getConversationId(), c -> new ArrayList<>())
                        .add(member);
            }
        }
        var written = new ArrayList<Written>();
        var documents = new ArrayList<MessageSearchIndex.Document>();
        var tasksOf = new HashMap<MessageSearchIndex.Document, Written>();
        var writable = new HashMap<String, Boolean>();
        boolean refreshed = false;
        for (var task : due) {
            var key = new RowKey(task.getConversationId(), task.getMessageId());
            var row = rows.get(key);
            long version = row == null ? task.getVersion() : Math.max(task.getVersion(), row.getMessageVersion());
            Instant sent = task.getSentAt();
            boolean deleted = !searchable.contains(key);
            String body = "";
            if (!deleted) {
                var text = new StringBuilder(
                        db.json.readTree(row.getContent()).path("text").asText());
                for (var name : names.getOrDefault(key, List.of())) {
                    text.append('\n').append(name);
                }
                body = text.toString();
            }
            var viewers = row == null
                    ? List.<String>of()
                    : members.getOrDefault(key.getConversationId(), List.of()).stream()
                            .filter(member -> member.getVisibleFromSeq() <= row.getSeq())
                            .map(member -> Long.toString(member.getUserId()))
                            .toList();
            String target = index.index(sent);
            if (!live.contains(target) && !deleted && !refreshed) {
                // A message of a month the list lacks, such as the first one of a new month.
                refreshed = true;
                rebuild(true);
                writable.clear();
            }
            var done = new Written(task, version);
            // An expired month without an index has nothing left to hide.
            if (writable.computeIfAbsent(target, this::writable)) {
                var document = new MessageSearchIndex.Document(
                        target, key.getConversationId(), key.getId(), version, sent, body, deleted, viewers);
                documents.add(document);
                tasksOf.put(document, done);
            } else {
                written.add(done);
            }
        }
        List<MessageSearchIndex.Document> failed;
        try {
            failed = index.writeAll(documents);
        } catch (RuntimeException unavailable) {
            LOG.warn("Indexing {} messages will be retried", documents.size(), unavailable);
            failed = documents;
        }
        var retried = new HashSet<>(failed);
        for (var document : documents) {
            if (!retried.contains(document)) {
                written.add(tasksOf.get(document));
            }
        }
        if (!failed.isEmpty()) {
            sync.retryAll(failed.stream()
                    .map(d -> new RowKey(d.conversationId(), d.messageId()))
                    .toList());
        }
        return written;
    }

    /** Whether documents of this index are written: a retained month, or an expired one whose index still exists. */
    private boolean writable(String target) {
        if (live.contains(target)) {
            return true;
        }
        if (!index.exists(target)) {
            return false;
        }
        // Indices of expired months may predate the write aliases.
        index.ensure(target);
        return true;
    }

    /**
     * Marks the written tasks completed only after the watermarks cover them, so a completed task is never ahead of
     * the watermark of its index. If the watermarks cannot be stored, the tasks stay pending and are written again.
     */
    private void complete(List<Written> written) {
        if (written.isEmpty()) {
            return;
        }
        var last = written.stream()
                .map(Written::task)
                .max(Comparator.comparing(MessageIndexTaskDO::getNextAttemptAt))
                .orElseThrow();
        var mark = new MessageSearchIndex.Watermark(
                last.getNextAttemptAt(), last.getConversationId(), last.getMessageId(), last.getVersion());
        // Every retained index gets the same watermark, so the startup comparison scans only recent tasks.
        var indices = live;
        index.advance(indices, mark);
        sync.completeAll(written.stream()
                .map(done -> {
                    var task = new MessageIndexTaskDO();
                    task.setConversationId(done.task().getConversationId());
                    task.setMessageId(done.task().getMessageId());
                    task.setVersion(done.version());
                    return task;
                })
                .toList());
        for (String name : indices) {
            seen.merge(name, mark.position(), (a, b) -> a.isAfter(b) ? a : b);
        }
    }

    /**
     * Checks the retained monthly indices against the database. A lost index, or indices newer than the database,
     * start a full rebuild; an index behind the database has its later tasks queued again. Indices are compared at
     * the first check of a process and whenever a watermark goes back.
     */
    public void rebuild() {
        rebuild(false);
    }

    private void rebuild(boolean refresh) {
        boolean building = rebuilds.countBuilding() > 0;
        var months = retainedMonths(refresh || building);
        var read = index.states(months.stream().map(this::name).toList());
        var states = new LinkedHashMap<YearMonth, MessageSearchIndex.State>();
        for (var month : months) {
            states.put(month, read.get(name(month)));
        }
        var lost = new ArrayList<String>();
        for (var entry : states.entrySet()) {
            var from = start(entry.getKey());
            if (!entry.getValue().exists()
                    && tasks.existsCompletedAfter(
                            from, start(entry.getKey().plusMonths(1)), from.minus(CLOCK_ALLOWANCE))) {
                lost.add(name(entry.getKey()));
            }
        }
        boolean ahead = !building && !compared && aheadOfDatabase(states.values());
        if (!lost.isEmpty() || ahead) {
            // Persist recovery before creating the missing index. A crash must not leave an empty
            // index looking healthy with all of its old database tasks marked completed.
            rebuilds.start(UUID.randomUUID().toString());
            building = true;
            if (ahead) {
                LOG.warn("The search indices are newer than the database; rebuilding them from the database");
                for (var entry : states.entrySet()) {
                    if (entry.getValue().exists()) {
                        index.delete(name(entry.getKey()));
                        entry.setValue(new MessageSearchIndex.State(false, null));
                    }
                }
            } else {
                LOG.warn("Search indices {} are missing; rebuilding the search index", lost);
            }
        }
        var names = new ArrayList<String>();
        for (var entry : states.entrySet()) {
            String name = name(entry.getKey());
            names.add(name);
            if (!entry.getValue().exists()) {
                // Lost indices come back once the rebuild is recorded; a month without completed tasks is new.
                index.ensure(name);
                seen.put(name, Instant.EPOCH);
                continue;
            }
            if (entry.getValue().watermark() == null) {
                // Indices from before watermarks also lack the write alias, which a rebuild needs as well.
                index.ensure(name);
            }
            if (!building) {
                catchUp(entry.getKey(), entry.getValue().watermark());
            }
        }
        live = List.copyOf(names);
        if (!building) {
            compared = true;
            return;
        }
        var current = rebuilds.findBuilding();
        if (current == null) {
            return;
        }
        var rows = messages.listForIndex(current.getCursorConversation(), current.getCursorMessage());
        if (rows.isEmpty()) {
            if (tasks.countPending() == 0) {
                rebuilds.finish(current.getGeneration());
            }
        } else if (!stopping) {
            // One statement for the page, without locking any conversation: sends go on while it runs.
            tasks.upsertPage(rows);
            MessageDO done = rows.getLast();
            rebuilds.advance(
                    current.getGeneration(),
                    current.getCursorConversation(),
                    current.getCursorMessage(),
                    done.getConversationId(),
                    done.getId());
        }
    }

    /**
     * The database was restored from before the newest write the indices hold: the task of that write is missing
     * or older. Those indices may hide changes the database no longer has, at versions it will not reach again.
     */
    private boolean aheadOfDatabase(Collection<MessageSearchIndex.State> states) {
        var latest = states.stream()
                .map(MessageSearchIndex.State::watermark)
                .filter(mark -> mark != null && mark.messageId() != 0)
                .max(Comparator.comparing(MessageSearchIndex.Watermark::position));
        if (latest.isEmpty()) {
            return false;
        }
        var mark = latest.get();
        Long version = tasks.findVersion(mark.conversationId(), mark.messageId());
        return version == null || version < mark.version();
    }

    /** Queues again the tasks an index may lack: those completed after its watermark, or all of a month without one. */
    private void catchUp(YearMonth month, MessageSearchIndex.Watermark mark) {
        String name = name(month);
        Instant observed = mark == null ? NO_WATERMARK : mark.position();
        Instant previous = seen.get(name);
        if (compared && previous != null && !observed.isBefore(previous)) {
            return;
        }
        Instant from = start(month);
        Instant to = start(month.plusMonths(1));
        Instant earliest = from.minus(CLOCK_ALLOWANCE);
        Instant since = null;
        if (mark == null) {
            // An index from before watermarks, or one whose watermark was removed.
            since = earliest;
        } else if (tasks.existsCompletedAfter(from, to, mark.position())) {
            var overlapped = mark.position().minus(CATCH_UP_OVERLAP);
            since = overlapped.isAfter(earliest) ? overlapped : earliest;
        }
        if (since != null) {
            int queued = 0;
            while (!stopping) {
                var page = tasks.listCompletedFrom(from, to, since, CATCH_UP_PAGE);
                if (!page.isEmpty()) {
                    queued += tasks.requeue(page);
                    since = page.getLast().getNextAttemptAt();
                }
                if (page.size() < CATCH_UP_PAGE) {
                    break;
                }
            }
            LOG.info(
                    "Search index {} is behind the database (watermark {}); queued {} index tasks again",
                    name,
                    mark == null ? "missing" : mark.position(),
                    queued);
        }
        seen.put(name, observed);
    }

    private String name(YearMonth month) {
        return index.index(start(month));
    }

    private List<YearMonth> retainedMonths(boolean refresh) {
        var now = YearMonth.now(ZoneOffset.UTC);
        var cached = months;
        if (cached == null || refresh || !now.equals(monthsReadIn)) {
            cached = messages.listRetainedMonths(db.messageRetentionYears()).stream()
                    .map(YearMonth::parse)
                    .toList();
            months = cached;
            monthsReadIn = now;
        }
        return cached;
    }

    private static Instant start(YearMonth month) {
        return month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    /**
     * Shutdown waits for the scheduled run: a run that sees the context closing writes no further rebuild page or
     * index task, and the cursor keeps what is done.
     */
    @EventListener(ContextClosedEvent.class)
    public void stopping() {
        stopping = true;
    }

    private void cleanExpiredIndices() {
        for (String name : index.indices()) {
            var month = index.month(name);
            if (month == null
                    || !month.plusMonths(1)
                            .atDay(1)
                            .atStartOfDay(ZoneOffset.UTC)
                            .plusYears(db.messageRetentionYears())
                            .toInstant()
                            .isBefore(Instant.now())) {
                continue;
            }
            var from = month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
            var to = month.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
            if (messages.countBetween(from, to) == 0 && tasks.countPendingBetween(from, to) == 0) {
                index.delete(name);
                seen.remove(name);
            }
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> search(
            ChatActor actor, String asAgent, String q, String conversation, String cursor, int limit) {
        long viewer = accounts.perspective(actor, asAgent);
        text(q, 1, 200);
        if (limit < 1 || limit > 100) {
            throw fail("INVALID_ARGUMENT");
        }
        if (conversation != null) {
            db.member(id(conversation), viewer);
        }
        if (rebuilds.countBuilding() > 0) {
            return map("items", List.of(), "nextCursor", null);
        }
        List<Object> after = null;
        if (cursor != null) {
            try {
                var token = db.json.readTree(new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8));
                if (token.path("viewer").asLong() != viewer
                        || !token.path("q").asText().equals(digest(q))
                        || !Objects.equals(token.path("conversation").asText(null), conversation)) {
                    throw fail("INVALID_ARGUMENT");
                }
                after = db.json.convertValue(token.path("after"), List.class);
            } catch (IllegalArgumentException | JacksonException malformed) {
                throw fail("INVALID_ARGUMENT");
            }
        }
        var items = new ArrayList<Map<String, Object>>();
        boolean exhausted = false;
        for (int batch = 0; batch < 10 && items.size() < limit; batch++) {
            var hits = index.search(q, viewer, conversation, after, 100);
            if (hits.isEmpty()) {
                exhausted = true;
                break;
            }
            var keys = hits.stream()
                    .map(hit -> new RowKey(hit.conversationId(), hit.messageId()))
                    .toList();
            var page = queries.views(viewer, keys, List.of()).messages();
            for (int i = 0; i < hits.size(); i++) {
                after = hits.get(i).sort();
                var value = page.get(keys.get(i));
                if (value != null && "normal".equals(value.get("status")) && "user".equals(value.get("kind"))) {
                    items.add(value);
                }
                if (items.size() == limit) {
                    break;
                }
            }
            if (hits.size() < 100 && items.size() < limit) {
                exhausted = true;
                break;
            }
        }
        String next = exhausted || after == null
                ? null
                : Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(db.json.writeValueAsBytes(
                                map("viewer", viewer, "q", digest(q), "conversation", conversation, "after", after)));
        return map("items", items, "nextCursor", next);
    }
}
