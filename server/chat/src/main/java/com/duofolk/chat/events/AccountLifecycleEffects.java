package com.duofolk.chat.events;

import com.duofolk.chat.connection.ConnectionPush;
import com.duofolk.chat.conversation.ConversationCreation;
import com.duofolk.chat.conversation.ConversationSequences;
import com.duofolk.chat.conversation.entity.ConversationDO;
import com.duofolk.chat.conversation.entity.ConversationMemberDO;
import com.duofolk.chat.conversation.mapper.ConversationMapper;
import com.duofolk.chat.conversation.mapper.ConversationMemberMapper;
import com.duofolk.chat.conversation.model.ConversationKind;
import com.duofolk.chat.events.entity.ChatAccountEventDO;
import com.duofolk.chat.events.entity.ChatLifecycleOperationDO;
import com.duofolk.chat.events.mapper.ChatAccountEventMapper;
import com.duofolk.chat.events.mapper.ChatLifecycleOperationMapper;
import com.duofolk.chat.messaging.ConversationStore;
import com.duofolk.chat.messaging.GroupService;
import com.duofolk.chat.messaging.TurnBridge;
import com.duofolk.chat.messaging.mapper.ChatLifecycleGateMapper;
import com.duofolk.chat.user.model.AccountStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.duofolk.chat.messaging.ChatValues.fail;

/**
 * Account status changes: bans, deactivations and their reversal.
 *
 * <p>The event's own transaction records it, moves the user's gate in chat and, for a ban or a deactivation, opens
 * an operation. The operation then works through the user's memberships in batches of {@link #BATCH}
 * conversations, one transaction each, and keeps its cursor (09 section 5.3 rule 8). A member insert reads the
 * gate it moved, so no new membership can appear behind the cursor. A batch that finds a newer status in the gate
 * ends the operation: the newer event decides from there. Only the cleanup of a deactivated Agent reports its end
 * to the user service, which refuses the Agent's reconnection until then.
 */
@Service
public class AccountLifecycleEffects {
    private static final Logger LOG = LoggerFactory.getLogger(AccountLifecycleEffects.class);
    static final int BATCH = 50;
    /**
     * How long an operation stays with the replica working through it after its last batch; a replica that stops
     * meanwhile leaves it to another replica's scan after this long.
     */
    static final int CLAIM_SECONDS = 60;

    static final int SCAN_LIMIT = 20;

    private final ConversationStore db;
    private final ChatAccountEventMapper events;
    private final ChatLifecycleGateMapper gates;
    private final ChatLifecycleOperationMapper operations;
    private final ConversationMapper conversations;
    private final ConversationMemberMapper members;
    private final ConversationCreation creation;
    private final ConversationSequences sequences;
    private final GroupService groups;
    private final TurnBridge turns;
    private final ConnectionPush push;
    private final AccountEventReceiptClient receipts;
    private final long generation;

    public AccountLifecycleEffects(
            ConversationStore db,
            ChatAccountEventMapper events,
            ChatLifecycleGateMapper gates,
            ChatLifecycleOperationMapper operations,
            ConversationMapper conversations,
            ConversationMemberMapper members,
            ConversationCreation creation,
            ConversationSequences sequences,
            GroupService groups,
            TurnBridge turns,
            ConnectionPush push,
            AccountEventReceiptClient receipts,
            @Value("${duofolk.recovery-generation}") long generation) {
        this.db = db;
        this.events = events;
        this.gates = gates;
        this.operations = operations;
        this.conversations = conversations;
        this.members = members;
        this.creation = creation;
        this.sequences = sequences;
        this.groups = groups;
        this.turns = turns;
        this.push = push;
        this.receipts = receipts;
        this.generation = generation;
    }

    /** A revoked session needs no database change: its connections are closed. */
    void revoked(AccountEvent event) {
        var data = event.data();
        push.close(
                event.aggregateId(),
                data.path("credentialId").asText(null),
                data.has("authorizationVersion")
                        ? data.path("authorizationVersion").asLong() - 1
                        : null,
                data.path("retainedCredentialId").asText(null),
                4003);
    }

    /**
     * Applies a status event in one transaction; true when it opened an operation whose batches are left to
     * {@link #process}. A replayed or outdated event changes nothing.
     */
    boolean start(AccountEvent event, ChatAccountEventDO row) {
        var data = event.data();
        long user = event.aggregateId();
        long version = event.version();
        boolean agent = event.type().equals("AgentStatusChanged");
        AccountStatus state = event.type().equals("UserDeactivated")
                ? AccountStatus.DEACTIVATED
                : AccountStatus.from(data.path("status").asText());
        if (state == null) {
            throw fail("INVALID_ARGUMENT");
        }
        var notices = agent && state == AccountStatus.BANNED
                ? List.of(new ConversationCreation.Notice(
                        event.dataId("ownerId"),
                        "agentBanned",
                        Map.of(
                                "agentId",
                                Long.toString(user),
                                "reason",
                                data.path("reason").asText("")),
                        event.occurredAt()))
                : List.<ConversationCreation.Notice>of();
        var applied = new AtomicBoolean();
        var opened = new AtomicBoolean();
        creation.commit(
                () -> creation.prepare(notices),
                prepared -> db.transactions().executeWithoutResult(status -> {
                    applied.set(false);
                    opened.set(false);
                    if (events.insertReceived(row) == 0) {
                        return;
                    }
                    // The user's gate first, then conversations (5.3 rule 4).
                    gates.ensure(user);
                    var gate = gates.lock(user);
                    boolean newer = gate.getStatusVersion() < version;
                    if (newer) {
                        gates.updateStatus(user, version, state);
                    }
                    boolean cleanup = agent && state == AccountStatus.DEACTIVATED;
                    // An outdated Agent cleanup has nothing left to do here but its receipt, which the user
                    // service still waits for.
                    if (newer && state != AccountStatus.ACTIVE || cleanup) {
                        var operation = new ChatLifecycleOperationDO();
                        operation.setCompleted(!newer);
                        operation.setEventId(event.id());
                        operation.setTaskId(row.getTaskId());
                        operation.setUserId(user);
                        operation.setStatusVersion(version);
                        operation.setStatus(state);
                        operation.setReceiptPending(cleanup);
                        operations.insertOperation(operation);
                        opened.set(true);
                    }
                    // The owner hears of the ban even when a newer status of the Agent arrived first.
                    creation.write(prepared);
                    applied.set(newer);
                }));
        if (!applied.get()) {
            return opened.get();
        }
        Long closeVersion = agent
                ? (state == AccountStatus.ACTIVE ? version - 1 : version)
                : data.has("authorizationVersion")
                        ? data.path("authorizationVersion").asLong() - 1
                        : version;
        push.close(user, null, closeVersion, null, state == AccountStatus.BANNED ? 4005 : 4003);
        return opened.get();
    }

    /**
     * Finishes the operations that a crash or a failure left open. Every replica runs it: one statement claims the
     * operations nobody holds, so each is worked through by one replica at a time.
     */
    public void scan() {
        String token = UUID.randomUUID().toString();
        if (operations.claimOpen(token, CLAIM_SECONDS, SCAN_LIMIT) == 0) {
            return;
        }
        for (String event : operations.listClaimed(token)) {
            work(event);
        }
    }

    /** Right after the event's commit: works through the operation unless a scan took it first. */
    public void processSafely(String event) {
        try {
            if (operations.claim(event, UUID.randomUUID().toString(), CLAIM_SECONDS) == 0) {
                return;
            }
        } catch (RuntimeException unavailable) {
            LOG.warn("Account cleanup {} is left to the lifecycle scan", event, unavailable);
            return;
        }
        work(event);
    }

    /** Works through an operation this replica holds; after a failure it gives the operation back. */
    private void work(String event) {
        try {
            process(event);
        } catch (RuntimeException failure) {
            LOG.warn("Account cleanup {} will be continued", event, failure);
            try {
                operations.release(event);
            } catch (RuntimeException unavailable) {
                // The claim lapses on its own.
                LOG.debug("Account cleanup {} stays claimed until its claim lapses", event, unavailable);
            }
        }
    }

    /** Works through the operation's remaining batches, then sends its receipt if one is due. */
    public void process(String event) {
        var operation = operations.find(event);
        if (operation == null) {
            return;
        }
        if (!operation.isCompleted() && operation.getStatus() == AccountStatus.BANNED) {
            // The banned person's Agents keep their own status; without this their turns wait for the offline grace.
            turns.cancelOwnedBy(operation.getUserId(), "agentRemoved");
        }
        while (!operation.isCompleted()) {
            if (!batch(operation)) {
                return;
            }
            operation = operations.find(event);
        }
        if (operation.isReceiptPending()) {
            receipts.send(new AccountEventReceiptClient.Receipt(operation.getTaskId(), event, generation));
            operations.receiptSent(event);
        }
    }

    /** One batch in one transaction; false when another worker moved the operation on meanwhile. */
    private boolean batch(ChatLifecycleOperationDO operation) {
        long user = operation.getUserId();
        var page = conversations.listMemberships(user, operation.getCursorConversation(), BATCH);
        // A deactivated member leaves each group with up to two notices, numbered before the transaction.
        var counts = new HashMap<Long, Integer>();
        if (operation.getStatus() == AccountStatus.DEACTIVATED) {
            page.stream()
                    .filter(c -> c.getKind() == ConversationKind.GROUP)
                    .forEach(c -> counts.put(c.getId(), GroupService.REMOVAL_NOTICES));
        }
        var first = counts.isEmpty() ? Map.<Long, Long>of() : sequences.reserveEach(counts);
        try {
            return committed(operation, page, first);
        } catch (DuplicateKeyException collision) {
            if (String.valueOf(collision.getMessage()).contains("uq_message_sequence")) {
                // The counters lost writes: raise them above the stored numbers before the batch is retried.
                counts.keySet().forEach(sequences::recover);
            }
            throw collision;
        }
    }

    private boolean committed(ChatLifecycleOperationDO operation, List<ConversationDO> page, Map<Long, Long> first) {
        long user = operation.getUserId();
        return Boolean.TRUE.equals(db.transactions().execute(status -> {
            var current = operations.lock(operation.getEventId());
            if (current.isCompleted() || current.getCursorConversation() != operation.getCursorConversation()) {
                return false;
            }
            var gate = gates.lockShared(user);
            boolean outdated = gate == null || gate.getStatusVersion() != operation.getStatusVersion();
            if (!outdated && !page.isEmpty()) {
                apply(operation, page, first);
            }
            boolean done = outdated || page.size() < BATCH;
            long cursor = page.isEmpty()
                    ? operation.getCursorConversation()
                    : page.getLast().getId();
            operations.advance(operation.getEventId(), cursor, done, CLAIM_SECONDS);
            return true;
        }));
    }

    /** Group members of a deactivated account leave; elsewhere, and for a ban, only its turns end. */
    private void apply(ChatLifecycleOperationDO operation, List<ConversationDO> page, Map<Long, Long> first) {
        long user = operation.getUserId();
        var ids = page.stream().map(ConversationDO::getId).toList();
        var kinds = new HashMap<Long, ConversationKind>();
        conversations.lockAll(ids).forEach(c -> kinds.put(c.getId(), c.getKind()));
        boolean deactivated = operation.getStatus() == AccountStatus.DEACTIVATED;
        for (ConversationMemberDO member : members.listForUser(user, ids)) {
            long conversation = member.getConversationId();
            if (deactivated && kinds.get(conversation) == ConversationKind.GROUP && first.containsKey(conversation)) {
                groups.removeInTransaction(
                        conversation,
                        user,
                        member.getMembershipId(),
                        "accountDeactivated",
                        null,
                        first.get(conversation));
            } else {
                turns.cancelMember(
                        conversation,
                        user,
                        member.getMembershipId(),
                        deactivated ? "accountDeactivated" : "accountBanned");
            }
        }
    }
}
