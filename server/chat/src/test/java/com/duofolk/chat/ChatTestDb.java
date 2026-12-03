package com.duofolk.chat;

import com.duofolk.chat.attachment.AttachmentObjects;
import com.duofolk.chat.attachment.AttachmentService;
import com.duofolk.chat.attachment.mapper.AttachmentObjectMapper;
import com.duofolk.chat.attachment.mapper.AttachmentTransferMapper;
import com.duofolk.chat.attachment.mapper.AttachmentUploadMapper;
import com.duofolk.chat.connection.ConnectionPush;
import com.duofolk.chat.connection.PresenceService;
import com.duofolk.chat.conversation.ConversationCreation;
import com.duofolk.chat.conversation.ConversationSequences;
import com.duofolk.chat.conversation.MemorySequences;
import com.duofolk.chat.conversation.mapper.ConversationMapper;
import com.duofolk.chat.conversation.mapper.ConversationMemberMapper;
import com.duofolk.chat.conversation.mapper.ConversationSequenceMapper;
import com.duofolk.chat.delivery.ConversationTurns;
import com.duofolk.chat.delivery.DeliveryMappers;
import com.duofolk.chat.delivery.TurnPrompts;
import com.duofolk.chat.delivery.mapper.AgentContextMapper;
import com.duofolk.chat.delivery.mapper.AgentContextVersionMapper;
import com.duofolk.chat.delivery.mapper.AgentLastOnlineMapper;
import com.duofolk.chat.delivery.mapper.AgentTurnMapper;
import com.duofolk.chat.delivery.mapper.TurnMemberFenceMapper;
import com.duofolk.chat.delivery.mapper.TurnResetReceiptMapper;
import com.duofolk.chat.delivery.mapper.TurnThinkingMapper;
import com.duofolk.chat.events.AccountEventHandler;
import com.duofolk.chat.events.AccountEventReceiptClient;
import com.duofolk.chat.events.AccountLifecycleEffects;
import com.duofolk.chat.events.mapper.ChatAccountEventMapper;
import com.duofolk.chat.events.mapper.ChatLifecycleOperationMapper;
import com.duofolk.chat.messaging.ChatAccounts;
import com.duofolk.chat.messaging.ChatAdministration;
import com.duofolk.chat.messaging.ChatRetention;
import com.duofolk.chat.messaging.ChatTestSupport;
import com.duofolk.chat.messaging.ChatValues;
import com.duofolk.chat.messaging.ConversationHistory;
import com.duofolk.chat.messaging.ConversationMessageRenderer;
import com.duofolk.chat.messaging.ConversationMessageView;
import com.duofolk.chat.messaging.ConversationNotifications;
import com.duofolk.chat.messaging.ConversationQueries;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.messaging.ConversationSummaries;
import com.duofolk.chat.messaging.GroupRoster;
import com.duofolk.chat.messaging.GroupService;
import com.duofolk.chat.messaging.Inbox;
import com.duofolk.chat.messaging.MessageFanout;
import com.duofolk.chat.messaging.MessageForwarding;
import com.duofolk.chat.messaging.MessageMutations;
import com.duofolk.chat.messaging.MessageReactions;
import com.duofolk.chat.messaging.MessageService;
import com.duofolk.chat.messaging.TurnBridge;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.mapper.AgentConnectionMapper;
import com.duofolk.chat.messaging.mapper.ChatGroupMapper;
import com.duofolk.chat.messaging.mapper.ChatLifecycleGateMapper;
import com.duofolk.chat.messaging.mapper.ChatRetentionMapper;
import com.duofolk.chat.messaging.mapper.ChatWarningMapper;
import com.duofolk.chat.messaging.mapper.ConversationListMapper;
import com.duofolk.chat.messaging.mapper.MessageAttachmentMapper;
import com.duofolk.chat.messaging.mapper.MessageDeletionMapper;
import com.duofolk.chat.messaging.mapper.MessageForwardEntryMapper;
import com.duofolk.chat.messaging.mapper.MessageIndexTaskMapper;
import com.duofolk.chat.messaging.mapper.MessageMapper;
import com.duofolk.chat.messaging.mapper.MessageQuoteMapper;
import com.duofolk.chat.messaging.mapper.MessageReactionMapper;
import com.duofolk.chat.messaging.mapper.MessageRenderMapper;
import com.duofolk.chat.search.MessageSearch;
import com.duofolk.chat.search.MessageSearchIndex;
import com.duofolk.chat.search.mapper.MessageSearchRebuildMapper;
import com.duofolk.chat.search.mapper.MessageSearchSyncMapper;
import com.duofolk.common.data.IdGenerator;
import com.duofolk.common.test.TestMybatis;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/** Mapper bundle and service factories for chat tests without a Spring context. */
public final class ChatTestDb {
    public final ConversationMapper conversations;
    public final ConversationMemberMapper members;
    public final MessageMapper messages;
    public final ChatGroupMapper groups;
    public final MessageIndexTaskMapper indexTasks;
    public final MessageQuoteMapper quotes;
    public final MessageReactionMapper reactions;
    public final MessageRenderMapper renders;
    public final MessageForwardEntryMapper forwardEntries;
    public final MessageDeletionMapper deletions;
    public final MessageAttachmentMapper attachments;
    public final ConversationListMapper lists;
    public final ChatWarningMapper warnings;
    public final ChatLifecycleGateMapper gates;
    public final TurnThinkingMapper thinking;
    public final AgentTurnMapper agentTurns;
    public final AgentConnectionMapper connections;
    public final AgentContextMapper contexts;
    public final AgentContextVersionMapper contextVersions;
    public final TurnMemberFenceMapper fences;
    public final TurnResetReceiptMapper resets;
    public final AgentLastOnlineMapper lastOnline;
    public final AttachmentUploadMapper uploads;
    public final AttachmentObjectMapper objects;
    public final AttachmentTransferMapper transfers;
    public final ChatAccountEventMapper accountEvents;
    public final ChatLifecycleOperationMapper lifecycleOperations;
    public final MessageSearchRebuildMapper searchRebuilds;
    public final ChatRetentionMapper retention;
    public final MessageSearchSyncMapper searchSync;
    public final ConversationSequenceMapper sequenceMapper;
    /** Counters in this process; a test that empties the tables also calls {@code sequences.clear()}. */
    public final MemorySequences sequences;
    /** Beans that services resolve lazily (notifications, pushes); tests register them when needed. */
    public final StaticListableBeanFactory beans = new StaticListableBeanFactory();
    /** Transactions started through the service proxies, to check that a call really runs in one. */
    public final AtomicInteger transactionsBegun = new AtomicInteger();

    private final Map<ConversationMessageView, ConversationMessageRenderer> renderers = new ConcurrentHashMap<>();
    /** Transactional proxies; joins the transactions of any manager on the same data source. */
    private final PlatformTransactionManager manager;

    public ChatTestDb(JdbcTemplate jdbc) {
        manager = new DataSourceTransactionManager(jdbc.getDataSource()) {
            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                transactionsBegun.incrementAndGet();
                super.doBegin(transaction, definition);
            }
        };
        var template = TestMybatis.template(jdbc.getDataSource(), "classpath*:mapper/**/*.xml");
        conversations = template.getMapper(ConversationMapper.class);
        members = template.getMapper(ConversationMemberMapper.class);
        messages = template.getMapper(MessageMapper.class);
        groups = template.getMapper(ChatGroupMapper.class);
        indexTasks = template.getMapper(MessageIndexTaskMapper.class);
        quotes = template.getMapper(MessageQuoteMapper.class);
        reactions = template.getMapper(MessageReactionMapper.class);
        renders = template.getMapper(MessageRenderMapper.class);
        forwardEntries = template.getMapper(MessageForwardEntryMapper.class);
        deletions = template.getMapper(MessageDeletionMapper.class);
        attachments = template.getMapper(MessageAttachmentMapper.class);
        lists = template.getMapper(ConversationListMapper.class);
        warnings = template.getMapper(ChatWarningMapper.class);
        gates = template.getMapper(ChatLifecycleGateMapper.class);
        thinking = template.getMapper(TurnThinkingMapper.class);
        agentTurns = template.getMapper(AgentTurnMapper.class);
        connections = template.getMapper(AgentConnectionMapper.class);
        contexts = template.getMapper(AgentContextMapper.class);
        contextVersions = template.getMapper(AgentContextVersionMapper.class);
        fences = template.getMapper(TurnMemberFenceMapper.class);
        resets = template.getMapper(TurnResetReceiptMapper.class);
        lastOnline = template.getMapper(AgentLastOnlineMapper.class);
        uploads = template.getMapper(AttachmentUploadMapper.class);
        objects = template.getMapper(AttachmentObjectMapper.class);
        transfers = template.getMapper(AttachmentTransferMapper.class);
        accountEvents = template.getMapper(ChatAccountEventMapper.class);
        lifecycleOperations = template.getMapper(ChatLifecycleOperationMapper.class);
        searchRebuilds = template.getMapper(MessageSearchRebuildMapper.class);
        retention = template.getMapper(ChatRetentionMapper.class);
        searchSync = template.getMapper(MessageSearchSyncMapper.class);
        sequenceMapper = template.getMapper(ConversationSequenceMapper.class);
        sequences = new MemorySequences(sequenceMapper);
    }

    private <T> T transactional(T target) {
        return TestMybatis.transactional(target, manager);
    }

    public ConversationStore store(IdGenerator ids, JsonMapper json, PlatformTransactionManager manager) {
        return new ConversationStore(
                json,
                ids,
                conversations,
                members,
                groups,
                beans.getBeanProvider(MessageFanout.class),
                beans.getBeanProvider(ConversationNotifications.class),
                indexTasks,
                messages,
                manager,
                TestSettings.chat());
    }

    public DeliveryMappers delivery() {
        return new DeliveryMappers(
                agentTurns,
                contexts,
                contextVersions,
                fences,
                resets,
                thinking,
                lastOnline,
                conversations,
                members,
                groups,
                messages,
                deletions,
                forwardEntries,
                uploads);
    }

    public ConversationTurns turns(
            ConversationStore db, Clock clock, long generation, ObjectProvider<MessageService> messages) {
        return transactional(new ConversationTurns(db, delivery(), clock, generation, messages));
    }

    public TurnPrompts prompts(ConversationStore db, AttachmentService attachments, ZoneId zone) {
        return new TurnPrompts(db, attachments, forwardEntries, zone);
    }

    public AttachmentService attachments(
            ConversationStore db,
            ChatAccounts accounts,
            AttachmentObjects files,
            String base,
            String prefix,
            String secret,
            long maximum) {
        return new AttachmentService(
                db,
                accounts,
                files,
                base,
                prefix,
                secret,
                maximum,
                uploads,
                objects,
                transfers,
                attachments,
                (key, now, window) -> 0,
                TestSettings.chat());
    }

    public AccountLifecycleEffects lifecycle(
            ConversationStore db,
            GroupService groups,
            TurnBridge turns,
            ConnectionPush push,
            ConversationCreation creation,
            AccountEventReceiptClient receipts,
            long generation) {
        return new AccountLifecycleEffects(
                db,
                accountEvents,
                gates,
                lifecycleOperations,
                conversations,
                members,
                creation,
                sequences,
                groups,
                turns,
                push,
                receipts,
                generation);
    }

    /** The account event handling of chat, applied as the consumer applies a received message. */
    public record AccountEvents(AccountEventHandler handler, AccountLifecycleEffects lifecycle) {
        /**
         * Applies the event and then the cleanup batches it opened, as the consumer's thread does: a failed batch
         * is left to the lifecycle scan.
         */
        public void apply(String body, Map<String, String> properties) {
            String cleanup = handler.handle(body, properties);
            if (cleanup != null) {
                lifecycle.processSafely(cleanup);
            }
        }

        /** Applies an event with the delivery properties of recovery generation 0. */
        public void apply(String task, String body) {
            apply(
                    body,
                    Map.of("taskId", task, "purpose", "account-event", "target", "chat", "recoveryGeneration", "0"));
        }
    }

    public AccountEvents accountEvents(
            ConversationStore db,
            GroupService groups,
            TurnBridge turns,
            ConnectionPush push,
            ConversationCreation creation,
            AccountEventReceiptClient receipts) {
        var lifecycle = lifecycle(db, groups, turns, push, creation, receipts, 0);
        return new AccountEvents(
                new AccountEventHandler(accountEvents, creation, lifecycle, db, db.json, 0), lifecycle);
    }

    /** The user's system conversation, created by a notice to them. */
    public long system(ConversationCreation creation, PlatformTransactionManager manager, long user) {
        var notices = List.of(new ConversationCreation.Notice(
                user, "agentCreated", Map.of("agentId", "0"), Instant.now().truncatedTo(ChronoUnit.SECONDS)));
        var transactions = new TransactionTemplate(manager);
        creation.commit(
                () -> creation.prepare(notices),
                prepared -> transactions.executeWithoutResult(status -> creation.write(prepared)));
        return conversations.listSystem(List.of(user)).getFirst().getId();
    }

    public MessageSearch search(
            ConversationStore db, MessageSearchIndex index, ConversationQueries queries, ChatAccounts accounts) {
        return new MessageSearch(db, index, queries, accounts, indexTasks, searchRebuilds, messages, searchSync);
    }

    public ConversationCreation creation(IdGenerator ids, JsonMapper json, ChatAccounts accounts) {
        return creation(ids, json, accounts, sequences);
    }

    public ConversationCreation creation(
            IdGenerator ids, JsonMapper json, ChatAccounts accounts, ConversationSequences sequences) {
        return new ConversationCreation(
                conversations,
                members,
                messages,
                sequences,
                ids,
                json,
                beans.getBeanProvider(ConversationNotifications.class),
                beans.getBeanProvider(MessageFanout.class),
                accounts);
    }

    /**
     * The direct conversation of the pair as a {@code FriendAdded} event creates it, with its notice; an existing
     * one gets another notice.
     */
    public long direct(ConversationCreation creation, PlatformTransactionManager manager, long first, long second) {
        var friendship = new ConversationCreation.Friendship(
                Math.min(first, second),
                Math.max(first, second),
                1,
                1,
                true,
                null,
                Instant.now().truncatedTo(ChronoUnit.SECONDS));
        var transactions = new TransactionTemplate(manager);
        creation.commit(
                () -> creation.prepare(friendship),
                prepared -> transactions.executeWithoutResult(status -> creation.write(prepared)));
        return conversations
                .findDirect(Math.min(first, second), Math.max(first, second))
                .getId();
    }

    public ConversationMessageView view(
            ConversationStore db, ChatAccounts accounts, AttachmentService attachments, TurnBridge turns) {
        var renderer = new ConversationMessageRenderer(db, members, renders, attachments);
        var view = new ConversationMessageView(db, messages, deletions, quotes, renderer);
        renderers.put(view, renderer);
        return view;
    }

    public ConversationQueries queries(
            ConversationStore db,
            ChatAccounts accounts,
            AttachmentService attachments,
            TurnBridge turns,
            ConversationMessageView view,
            ConversationSummaries summaries,
            ConversationHistory history) {
        var queries = new ConversationQueries(
                db,
                accounts,
                attachments,
                turns,
                view,
                summaries,
                history,
                conversations,
                members,
                messages,
                forwardEntries,
                thinking,
                lists,
                beans.getBeanProvider(ConversationNotifications.class));
        // The read event to the reader's other tabs is written before the read returns, so a test sees it at once.
        ChatTestSupport.inject(queries, "afterReply", (Executor) Runnable::run);
        return queries;
    }

    public ConversationSummaries summaries(ConversationStore db) {
        return new ConversationSummaries(db, lists);
    }

    public ConversationHistory history(ConversationStore db, ConversationMessageView view) {
        return new ConversationHistory(messages, renders, renderer(view));
    }

    /** The renderer behind a view made by {@link #view}. */
    public ConversationMessageRenderer renderer(ConversationMessageView view) {
        return renderers.get(view);
    }

    public MessageMutations mutations(ConversationStore db, ChatAccounts accounts, TurnBridge turns) {
        return new MessageMutations(
                db, turns, messages, deletions, attachments, beans.getBeanProvider(ConversationNotifications.class));
    }

    public MessageService messageService(
            ConversationStore db, ChatAccounts accounts, AttachmentService attachments, TurnBridge turns) {
        return messageService(db, accounts, attachments, turns, mutations(db, accounts, turns));
    }

    public MessageService messageService(
            ConversationStore db,
            ChatAccounts accounts,
            AttachmentService attachments,
            TurnBridge turns,
            MessageMutations mutations) {
        return messageService(db, accounts, attachments, mutations, sequences);
    }

    /**
     * Takes numbers from {@code sequences}. The conversation row is updated in place after each receipt, before
     * the send returns, so that a test sees it at once.
     */
    public MessageService messageService(
            ConversationStore db,
            ChatAccounts accounts,
            AttachmentService attachments,
            MessageMutations mutations,
            ConversationSequences sequences) {
        var service = new MessageService(
                db,
                accounts,
                attachments,
                mutations,
                messages,
                beans.getBean(MessageFanout.class),
                quotes,
                forwardEntries,
                sequences,
                new SimpleMeterRegistry(),
                TestSettings.chat(),
                TestSettings.deployment());
        return service;
    }

    public MessageForwarding forwarding(ChatAccounts accounts, AttachmentService attachments, ConversationStore db) {
        return new MessageForwarding(messages, forwardEntries, accounts, attachments, db.json);
    }

    public GroupRoster roster(ConversationStore db, ChatAccounts accounts) {
        return new GroupRoster(db, accounts, members, gates);
    }

    /** Group operations on {@link #sequences}; the summaries they change are sent before the call returns. */
    public GroupService groupService(ConversationStore db, ChatAccounts accounts, TurnBridge turns) {
        return groupService(db, accounts, turns, sequences, Runnable::run);
    }

    public GroupService groupService(
            ConversationStore db,
            ChatAccounts accounts,
            TurnBridge turns,
            ConversationSequences sequences,
            Executor later) {
        return new GroupService(
                db,
                accounts,
                turns,
                conversations,
                members,
                groups,
                roster(db, accounts),
                sequences,
                TestSettings.chat(),
                later);
    }

    public ConversationNotifications notifications(MessageFanout fanout, Inbox inbox) {
        return new ConversationNotifications(fanout, inbox, beans.getBeanProvider(ConversationQueries.class));
    }

    public ChatRetention retention(ConversationStore db) {
        return new ChatRetention(db, retention, thinking);
    }

    public MessageReactions reactions(
            ConversationStore db,
            ChatAccounts accounts,
            ConversationQueries queries,
            ConversationNotifications notifications) {
        return new MessageReactions(db, notifications, reactions, messages);
    }

    public ChatAdministration administration(
            ConversationStore db,
            ChatAccounts accounts,
            ConversationCreation creation,
            PresenceService presence,
            TurnBridge turns) {
        return new ChatAdministration(db, accounts, creation, presence, turns, warnings, connections);
    }

    /**
     * Delivers before the commit returns, so a test sees the events at once. Like production, delivery runs on its
     * own thread: on the committing thread it would join the finished transaction.
     */
    public MessageFanout fanout(
            ConversationStore db, ConversationMessageView view, Inbox inbox, MeterRegistry metrics) {
        return new MessageFanout(
                db,
                messages,
                members,
                deletions,
                view,
                renderer(view),
                inbox,
                beans.getBeanProvider(TurnBridge.class),
                beans.getBeanProvider(ConversationQueries.class),
                metrics) {
            @Override
            public void changed(long conversation, long message) {
                ChatValues.afterCommit(() -> onItsOwnThread(() -> deliver(conversation, message)));
            }

            @Override
            public void changedAll(long conversation, java.util.List<Long> changed) {
                ChatValues.afterCommit(() -> onItsOwnThread(() -> deliverChanged(conversation, changed)));
            }

            @Override
            public void created(
                    MessageDO row,
                    ConversationMessageView.SentQuotes quotes,
                    java.util.List<com.duofolk.chat.conversation.entity.ConversationMemberDO> visible) {
                ChatValues.afterCommit(() ->
                        onItsOwnThread(() -> deliver(row.getConversationId(), row.getId(), row, quotes, visible)));
            }

            @Override
            public void createdNotices(long conversation, java.util.List<Long> notices) {
                ChatValues.afterCommit(() -> onItsOwnThread(() -> deliverNotices(conversation, notices)));
            }
        };
    }

    private static void onItsOwnThread(Runnable work) {
        try {
            Thread.ofVirtual().start(work).join();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * The fanout, its change streams and the notifications built on them, registered for the services that
     * resolve them lazily. Call before {@link #messageService}.
     */
    public ChatTestSupport.MemoryInbox delivery(
            ConversationStore db, ConversationMessageView view, ConnectionPush push, MeterRegistry metrics) {
        var inbox = new ChatTestSupport.MemoryInbox(push);
        var fanout = fanout(db, view, inbox, metrics);
        beans.addBean("fanout", fanout);
        beans.addBean("inbox", inbox);
        beans.addBean("notifications", notifications(fanout, inbox));
        return inbox;
    }
}
