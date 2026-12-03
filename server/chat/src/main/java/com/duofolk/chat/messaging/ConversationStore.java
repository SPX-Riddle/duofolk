package com.duofolk.chat.messaging;

import com.duofolk.chat.ChatProperties;
import com.duofolk.chat.conversation.entity.ConversationDO;
import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.conversation.mapper.ConversationMapper;
import com.duofolk.chat.conversation.mapper.ConversationMemberMapper;
import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.messaging.entity.MessageDO;
import com.duofolk.chat.messaging.mapper.ChatGroupMapper;
import com.duofolk.chat.messaging.mapper.MessageIndexTaskMapper;
import com.duofolk.chat.messaging.mapper.MessageMapper;
import com.duofolk.chat.messaging.model.GroupStatus;
import com.duofolk.chat.messaging.model.MessageStatus;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.data.IdGenerator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.map;

/**
 * Shared conversation primitives: the row lock that serializes every conversation mutation, membership
 * checks, system messages and the transaction templates.
 *
 * <p>Chat services call accounts and push frames outside database transactions, so most of them commit in
 * explicit segments with {@link #transactions()}. A method whose whole body is one transaction uses
 * {@code @Transactional} instead.
 */
@Component
public class ConversationStore {
    public final JsonMapper json;
    public final IdGenerator ids;
    private final ConversationMapper conversations;
    private final ConversationMemberMapper members;
    private final ChatGroupMapper groups;
    /** Lazy: delivery reads the conversations through this class. */
    private final ObjectProvider<MessageFanout> fanout;

    private final ObjectProvider<ConversationNotifications> notifications;
    private final MessageIndexTaskMapper indexes;
    private final MessageMapper messages;
    private final TransactionTemplate transactions;
    private final TransactionTemplate separateTransactions;
    private final TransactionTemplate oneConnection;

    private final int messageRetentionYears;
    private final int thinkingRetentionDays;

    public ConversationStore(
            JsonMapper json,
            IdGenerator ids,
            ConversationMapper conversations,
            ConversationMemberMapper members,
            ChatGroupMapper groups,
            ObjectProvider<MessageFanout> fanout,
            ObjectProvider<ConversationNotifications> notifications,
            MessageIndexTaskMapper indexes,
            MessageMapper messages,
            PlatformTransactionManager manager,
            ChatProperties chat) {
        this.json = json;
        this.messageRetentionYears = chat.messageRetentionYears();
        this.thinkingRetentionDays = chat.thinkingRetentionDays();
        this.ids = ids;
        this.conversations = conversations;
        this.members = members;
        this.groups = groups;
        this.fanout = fanout;
        this.notifications = notifications;
        this.indexes = indexes;
        this.messages = messages;
        this.transactions = new TransactionTemplate(manager);
        this.separateTransactions = new TransactionTemplate(manager);
        separateTransactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.oneConnection = new TransactionTemplate(manager);
        oneConnection.setPropagationBehavior(TransactionDefinition.PROPAGATION_SUPPORTS);
    }

    public int messageRetentionYears() {
        return messageRetentionYears;
    }

    public int thinkingRetentionDays() {
        return thinkingRetentionDays;
    }

    public Instant messageCutoff() {
        return Instant.now()
                .atZone(ZoneOffset.UTC)
                .minusYears(messageRetentionYears)
                .toInstant();
    }

    /** Joins the current transaction or starts one; used where account calls or pushes surround it. */
    public TransactionTemplate transactions() {
        return transactions;
    }

    /** Always commits on its own, even inside another transaction. */
    public TransactionTemplate separateTransactions() {
        return separateTransactions;
    }

    /**
     * No transaction and none of its round trips (09 section 7), but every statement inside runs on one connection:
     * for a request that opens and commits its own transaction and is rolled back on that connection when it fails.
     */
    public TransactionTemplate oneConnection() {
        return oneConnection;
    }

    public List<ConversationMemberDO> visibleMembers(long conversation, long seq) {
        return members.listVisibleMembers(conversation, seq);
    }

    public ConversationDO lock(long conversation) {
        var row = conversations.lockById(conversation);
        if (row == null) {
            throw fail("NOT_FOUND");
        }
        return row;
    }

    public ConversationMemberDO member(long conversation, long user) {
        var row = members.selectMember(conversation, user);
        if (row == null) {
            throw fail("NOT_FOUND");
        }
        return row;
    }

    public ConversationMemberDO memberOrNull(long conversation, long user) {
        return members.selectMember(conversation, user);
    }

    public void writable(ConversationDO conversation) {
        if (conversation.getKind() == ConversationKind.SYSTEM) {
            throw fail("FORBIDDEN");
        }
        if (conversation.getKind() == ConversationKind.GROUP
                && groups.selectStatus(conversation.getId()) != GroupStatus.ACTIVE) {
            throw fail("FORBIDDEN");
        }
    }

    /** Tells these members that their summary of the conversation changed, or that they left it. */
    public void changed(long conversation, List<Long> users) {
        notifications.getObject().changed(conversation, users);
    }

    /** The members who receive change stream events; Agents read conversations through their turns. */
    public List<Long> humans(long conversation) {
        return members.listMembers(conversation).stream()
                .filter(m -> m.getUserType() == UserType.HUMAN)
                .map(ConversationMemberDO::getUserId)
                .toList();
    }

    /** A system message's type and parameters. */
    public record Notice(String type, Map<String, ?> params) {}

    /**
     * Writes system messages of an existing conversation numbered from {@code firstSeq} in the caller's
     * transaction, in two statements, and delivers them after the commit. The caller took the numbers from
     * {@code ConversationSequences} before the transaction began. Returns the message IDs.
     */
    public List<Long> system(long conversation, long firstSeq, List<Notice> notices) {
        var written = insertSystem(conversation, firstSeq, notices);
        conversations.raiseLastSeq(Map.of(conversation, firstSeq + notices.size() - 1));
        return written;
    }

    /**
     * The first system messages of a conversation the caller's transaction is creating, numbered from 1; the
     * caller wrote {@code last_seq} with the row. A new conversation takes no numbers from
     * {@code ConversationSequences}: its counter starts later above that {@code last_seq}.
     */
    public List<Long> systemOfNew(long conversation, List<Notice> notices) {
        return insertSystem(conversation, 1, notices);
    }

    private List<Long> insertSystem(long conversation, long firstSeq, List<Notice> notices) {
        var rows = new ArrayList<MessageDO>();
        Instant now = Instant.now();
        for (int i = 0; i < notices.size(); i++) {
            var row = new MessageDO();
            row.setConversationId(conversation);
            row.setId(ids.nextId());
            row.setSeq(firstSeq + i);
            var notice = notices.get(i);
            row.setContent(json.writeValueAsString(map("type", notice.type(), "params", notice.params())));
            row.setSentAt(now);
            rows.add(row);
        }
        messages.insertSystemMessages(rows);
        var written = rows.stream().map(MessageDO::getId).toList();
        // The notices of one operation are delivered together.
        fanout.getObject().createdNotices(conversation, written);
        return written;
    }

    /** One system message with a number taken before the transaction; see {@link #system(long, long, List)}. */
    public long system(long conversation, long seq, String type, Map<String, ?> params) {
        return system(conversation, seq, List.of(new Notice(type, params))).getFirst();
    }

    public void index(long conversation, long message, long version, Instant sent, String operation) {
        indexes.upsert(conversation, message, version, sent, operation);
    }

    /** Search index tasks for these messages of one conversation as they are now, in one statement. */
    public void indexAll(long conversation, List<MessageDO> rows) {
        var normal = rows.stream()
                .filter(row -> row.getStatus() == MessageStatus.NORMAL)
                .toList();
        if (!normal.isEmpty()) {
            indexes.upsertAll(conversation, normal, "upsert");
        }
    }
}
