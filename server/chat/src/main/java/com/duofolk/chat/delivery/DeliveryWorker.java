package com.duofolk.chat.delivery;

import com.duofolk.chat.ChatProperties;
import com.duofolk.chat.connection.ConnectionPush;
import com.duofolk.chat.connection.ConnectionRoutes;
import com.duofolk.chat.delivery.entity.AgentTurnDO;
import com.duofolk.chat.delivery.mapper.AgentTurnMapper;
import com.duofolk.chat.delivery.model.TurnState;
import com.duofolk.chat.messaging.AgentConnectionLifecycle;
import com.duofolk.chat.messaging.ChatAccounts;
import com.duofolk.chat.messaging.ConversationNotifications;
import com.duofolk.chat.user.model.UserType;
import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.protocol.ProtocolError;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

import static com.duofolk.chat.delivery.DeliveryValues.RECONCILE_GRACE_SECONDS;
import static com.duofolk.chat.delivery.DeliveryValues.outsideTransaction;
import static com.duofolk.chat.delivery.DeliveryValues.sequence;
import static com.duofolk.chat.messaging.ChatValues.fail;
import static com.duofolk.chat.messaging.ChatValues.id;
import static com.duofolk.chat.messaging.ChatValues.map;

/**
 * Sends queued turns to the replica's Agent connections, forwards live events
 * from memory, and runs the scans that end every stuck state. Durable state is
 * in agent_turn; pushes and wakeups are best effort and repeated by scans.
 */
@Component
public class DeliveryWorker implements ConversationTurns.Listener {
    private static final Logger LOG = LoggerFactory.getLogger(DeliveryWorker.class);
    private final JsonMapper json;
    private final ConversationTurns turns;
    private final AgentTurnMapper turnRows;
    private final TurnPrompts prompts;
    private final ChatAccounts accounts;
    private final ConnectionPush push;
    private final ObjectProvider<ConversationNotifications> notifications;
    private final MeterRegistry metrics;
    private final Clock clock;
    private final long offlineGraceSeconds;
    private final TurnRoutes routes = new TurnRoutes();
    private final DeliveryScan scans;
    /**
     * When this replica last asked a connector to stop each turn, so the scan repeats a stop every 30 seconds
     * rather than on every run. Losing it repeats a stop once more; the turn row decides whether a stop is due.
     */
    private final Map<String, Instant> stopsSent = new ConcurrentHashMap<>();

    private final Object[] sendLocks =
            IntStream.range(0, 256).mapToObj(i -> new Object()).toArray();

    @Autowired
    public DeliveryWorker(
            JsonMapper json,
            DeliveryMappers data,
            ConversationTurns turns,
            TurnPrompts prompts,
            ChatAccounts accounts,
            @Lazy ConnectionPush push,
            ObjectProvider<ConversationNotifications> notifications,
            MeterRegistry metrics,
            ChatProperties chat) {
        this(
                json,
                data,
                turns,
                prompts,
                accounts,
                push,
                notifications,
                metrics,
                Clock.systemUTC(),
                chat.offlineGraceSeconds());
    }

    public DeliveryWorker(
            JsonMapper json,
            DeliveryMappers data,
            ConversationTurns turns,
            TurnPrompts prompts,
            ChatAccounts accounts,
            ConnectionPush push,
            ObjectProvider<ConversationNotifications> notifications,
            MeterRegistry metrics,
            Clock clock,
            long offlineGraceSeconds) {
        this.notifications = notifications;
        this.json = json;
        this.turns = turns;
        this.turnRows = data.turns();
        this.scans = new DeliveryScan(this, turns, data.lastOnline(), push, metrics, clock, offlineGraceSeconds);
        this.prompts = prompts;
        this.accounts = accounts;
        this.push = push;
        this.metrics = metrics;
        this.clock = clock;
        this.offlineGraceSeconds = offlineGraceSeconds;
        turns.listen(this);
        metrics.gauge("chat.turns.queued", this, w -> w.turnRows.countQueued());
        metrics.gauge("chat.turns.in_flight", this, w -> w.turnRows.countAllInFlight());
        metrics.gauge("chat.turns.agent_to_agent", this, w -> w.turnRows.countFromAgents());
    }

    void failed(String stage, long conversation, long turn, RuntimeException failure) {
        metrics.counter("chat.delivery.failures", "stage", stage).increment();
        // Exception messages can carry result content or upload URLs, so only the type is logged at warn.
        LOG.warn(
                "Delivery work will retry: stage={}, conversationId={}, turnId={}, error={}",
                stage,
                conversation,
                turn,
                failure.getClass().getName());
        LOG.debug("Delivery failure detail", failure);
    }

    public void changed(long c, long t) {
        notifyTurn(c, t);
    }

    /** A new turn's trigger has just been delivered to its sender, so its state needs no read to be shown. */
    @Override
    public void created(AgentTurnDO row) {
        updated(row);
    }

    /** The state as its transaction wrote it; the trigger's sender sees it without a read. */
    @Override
    public void updated(AgentTurnDO row) {
        if (row.getTriggerSenderType() == UserType.HUMAN) {
            long viewer = row.getTriggerSenderId();
            notifications.getObject().turn(viewer, row.getConversationId(), turns.state(row, viewer));
        }
    }

    public void available(long agent) {
        push.deliveryAvailable(agent);
    }

    /** An Agent that looked offline before the commit may have connected since, so its routes are read again. */
    @Override
    public void available(long agent, long conversation, List<ConnectionRoutes.Route> routes) {
        if (routes == null || routes.isEmpty()) {
            push.deliveryAvailable(agent);
        } else {
            push.deliveryAvailable(agent, conversation, routes);
        }
    }

    public void cancelled(long agent, long c, long t, String reason) {
        stopsSent.put(TurnRoutes.Route.key(agent, c, t), clock.instant());
        for (String connection : push.connections(agent)) {
            push.connection(agent, connection, DeliveryValues.cancelFrame(c, t, reason));
        }
    }

    /** The senders' states in one change stream round trip, the stops in one route read for all the Agents. */
    @Override
    public void cancelledAll(List<AgentTurnDO> rows, String reason) {
        if (rows.isEmpty()) {
            return;
        }
        long c = rows.getFirst().getConversationId();
        var states = new LinkedHashMap<Long, List<Map<String, Object>>>();
        var stops = new LinkedHashMap<Long, List<Map<String, Object>>>();
        for (var row : rows) {
            if (row.getTriggerSenderType() == UserType.HUMAN) {
                long viewer = row.getTriggerSenderId();
                states.computeIfAbsent(viewer, v -> new ArrayList<>()).add(turns.state(row, viewer));
            }
            if (row.isInFlight()) {
                stopsSent.put(TurnRoutes.Route.key(row.getAgentId(), c, row.getTurnId()), clock.instant());
                stops.computeIfAbsent(row.getAgentId(), a -> new ArrayList<>())
                        .add(DeliveryValues.cancelFrame(c, row.getTurnId(), reason));
            }
        }
        notifications.getObject().turns(c, states);
        push.frames(stops);
    }

    void notifyTurn(long c, long t) {
        var row = turns.turn(c, t);
        if (row.getTriggerSenderType() != UserType.HUMAN) {
            return;
        }
        long viewer = row.getTriggerSenderId();
        var state = turns.state(c, t, viewer);
        if (state != null) {
            notifications.getObject().turn(viewer, c, state);
        }
    }

    /** Every few seconds on the replica holding the scan lease (DeliveryMaintenance); all work is idempotent. */
    public void scan() {
        outsideTransaction();
        scans.run();
    }

    /** Sends the stops of these cancelled turns again, with one route read for all their Agents. */
    void resendStops(List<AgentTurnDO> rows) {
        var stops = new LinkedHashMap<Long, List<Map<String, Object>>>();
        for (var row : rows) {
            long c = row.getConversationId();
            stopsSent.put(TurnRoutes.Route.key(row.getAgentId(), c, row.getTurnId()), clock.instant());
            stops.computeIfAbsent(row.getAgentId(), a -> new ArrayList<>())
                    .add(DeliveryValues.cancelFrame(c, row.getTurnId(), String.valueOf(row.getCancelReason())));
        }
        push.frames(stops);
    }

    Instant lastStop(long agent, long c, long t) {
        return stopsSent.get(TurnRoutes.Route.key(agent, c, t));
    }

    void forgetStopsBefore(Instant cutoff) {
        stopsSent.values().removeIf(sent -> sent.isBefore(cutoff));
    }

    /** Runs on the replica holding the Agent's connection. */
    public void send(long agent, String connection) {
        send(agent, connection, null);
    }

    /**
     * A wakeup for a new turn names its conversation and sends only there; scans, reconnects and freed slots pass
     * null and also cover resends and every conversation with queued turns.
     */
    public void send(long agent, String connection, Long conversation) {
        outsideTransaction();
        // The route owner serializes frames for an Agent even when wakeups arrive concurrently.
        synchronized (sendLocks[Math.floorMod(Long.hashCode(agent), sendLocks.length)]) {
            if (conversation != null) {
                sendNext(agent, connection, conversation);
                return;
            }
            for (var key : turns.dueResends(agent, connection)) {
                long c = key.getConversationId();
                long t = key.getTurnId();
                try {
                    var snapshot = turns.resend(agent, connection, c, t);
                    if (snapshot != null && deliver(agent, connection, snapshot)) {
                        metrics.counter("chat.delivery.retries").increment();
                    }
                } catch (ApiException failure) {
                    if (failure.error().code() == ProtocolError.CREDENTIAL_INVALID.code) {
                        throw failure;
                    }
                    failed("send", c, t, failure);
                } catch (RuntimeException failure) {
                    failed("send", c, t, failure);
                }
            }
            for (long c : turns.pendingConversations(agent)) {
                sendNext(agent, connection, c);
            }
        }
    }

    /** Each conversation is serial; a turn that cannot be sent frees the slot for the next. */
    private void sendNext(long agent, String connection, long c) {
        long t = 0;
        try {
            for (int attempt = 0; attempt < 20; attempt++) {
                var snapshot = turns.claimNext(agent, connection, c);
                if (snapshot == null) {
                    return;
                }
                t = snapshot.turn().getTurnId();
                if (deliver(agent, connection, snapshot)) {
                    return;
                }
            }
        } catch (ApiException failure) {
            if (failure.error().code() == ProtocolError.CREDENTIAL_INVALID.code) {
                throw failure;
            }
            failed("send", c, t, failure);
        } catch (RuntimeException failure) {
            failed("send", c, t, failure);
        }
    }

    /**
     * Renders and pushes a turn already recorded as sent. Returns false when the turn ended instead; a temporary
     * failure throws and the resend retries. The account states were checked with the wakeup's account record and
     * the conversation's own state in the transaction, so no account authority is asked here.
     */
    private boolean deliver(long agent, String connection, ConversationTurns.Snapshot snapshot) {
        var row = snapshot.turn();
        long c = row.getConversationId();
        long t = row.getTurnId();
        var later = new ArrayList<Runnable>();
        var frame = prompts.frame(snapshot, accounts.displayProfiles(PromptProfiles.ids(snapshot, json), later::add));
        if (json.writeValueAsBytes(frame).length > 1048576) {
            turns.invalidate(c, t, "MESSAGE_TOO_LONG");
            later.forEach(Runnable::run);
            return false;
        }
        routes.put(new TurnRoutes.Route(
                agent,
                c,
                t,
                row.getTriggerSenderType() == UserType.HUMAN ? row.getTriggerSenderId() : null,
                row.getOwnerId(),
                row.getTriggerMessageId(),
                row.getStateVersion(),
                connection,
                clock.instant(),
                null,
                false));
        push.direct(agent, connection, frame);
        later.forEach(Runnable::run);
        return true;
    }

    /** hello: the connector's report is authoritative for every in-flight turn of the Agent. */
    void opened(long agent, String connection, List<AgentConnectionLifecycle.TurnRef> reported) {
        var held = new HashSet<String>();
        for (var ref : reported) {
            held.add(activeKey(agent, ref));
        }
        for (var key : turns.inFlight(agent)) {
            long c = key.getConversationId();
            long t = key.getTurnId();
            boolean holds = held.contains(TurnRoutes.Route.key(agent, c, t));
            turns.reconcile(agent, connection, c, t, holds, null);
            if (holds) {
                remember(agent, connection, c, t);
            } else {
                routes.remove(agent, c, t);
            }
        }
    }

    private void remember(long agent, String connection, long c, long t) {
        AgentTurnDO row = turns.route(agent, c, t);
        var stopped = row == null ? turns.turn(c, t) : null;
        if (row == null && (stopped == null || stopped.getState() != TurnState.CANCELLED)) {
            return;
        }
        var source = row != null ? row : stopped;
        routes.put(new TurnRoutes.Route(
                agent,
                c,
                t,
                source.getTriggerSenderType() == UserType.HUMAN ? source.getTriggerSenderId() : null,
                source.getOwnerId(),
                source.getTriggerMessageId(),
                source.getStateVersion(),
                connection,
                clock.instant(),
                clock.instant(),
                row == null));
    }

    void ready(long agent, String connection) {
        send(agent, connection);
    }

    void disconnected(long agent, String connection) {
        routes.drop(connection);
    }

    /** ping: only a turn the server expects but the connector no longer reports reaches the database. */
    void heartbeat(long agent, String connection, List<AgentConnectionLifecycle.TurnRef> reported) {
        var keys = new HashSet<String>();
        for (var ref : reported) {
            keys.add(activeKey(agent, ref));
        }
        Instant before = clock.instant().minusSeconds(RECONCILE_GRACE_SECONDS);
        boolean released = false;
        for (var route : routes.missing(connection, keys, before)) {
            if (turns.reconcile(agent, connection, route.conversation(), route.turn(), false, before)) {
                released = true;
                routes.remove(agent, route.conversation(), route.turn());
            }
        }
        for (var route : routes.cancelledAmong(connection, keys)) {
            push.connection(
                    agent,
                    connection,
                    DeliveryValues.cancelFrame(
                            route.conversation(),
                            route.turn(),
                            turns.turn(route.conversation(), route.turn()).getCancelReason()));
        }
        if (released) {
            send(agent, connection);
        }
    }

    private static String activeKey(long agent, AgentConnectionLifecycle.TurnRef ref) {
        if ("chat".equals(ref.turnType())) {
            return TurnRoutes.Route.key(agent, ref.conversationId(), ref.turnId());
        }
        return "event:" + agent + ":" + ref.turnId();
    }

    /**
     * A turn still as it was sent becomes processing with one conditional update, and its sender sees the state
     * this replica already knows. Anything else, or a turn this replica does not remember, is decided from its row.
     */
    void acked(long agent, String connection, long c, long t) {
        var known = routes.get(agent, c, t);
        if (known != null && !known.cancelled() && turns.acknowledgeQueued(agent, connection, c, t, known.version())) {
            routes.put(known.on(connection, known.sentAt()).acked(clock.instant()));
            if (known.viewer() != null) {
                notifications
                        .getObject()
                        .turn(
                                known.viewer(),
                                c,
                                TurnViews.state(
                                        c, t, agent, known.trigger(), TurnState.PROCESSING, known.version() + 1));
            }
            return;
        }
        turns.ack(agent, connection, c, t);
        var route = routes.get(agent, c, t);
        if (route == null) {
            remember(agent, connection, c, t);
        } else {
            routes.put(route.on(connection, route.sentAt()).acked(clock.instant()));
        }
    }

    void finished(long agent, long c, long t) {
        routes.remove(agent, c, t);
    }
    /** A cancelTurn frame reached the Agent's replica; later pings repeat it while the turn is still reported. */
    void stopping(long agent, long c, long t) {
        routes.update(agent, c, t, TurnRoutes.Route::stopped);
    }

    /** Live events: memory only. The final turnResult is authoritative. */
    void event(long agent, String connection, Map<String, Object> data) {
        if (data.containsKey("kind")) {
            throw fail("INVALID_MESSAGE");
        }
        if (!"chat".equals(TurnResults.string(data, "turnType"))) {
            throw fail("INVALID_MESSAGE");
        }
        String kind = TurnResults.string(data, "streamType");
        if (!Set.of("text", "thinking", "tool").contains(kind)) {
            throw fail("INVALID_MESSAGE");
        }
        long c = id(TurnResults.string(data, "conversationId"));
        long t = id(TurnResults.string(data, "turnId"));
        String seq = Long.toString(sequence(data.get("streamSeq")));
        String text = TurnResults.string(data, "text");
        if (text.codePointCount(0, text.length()) > 16000) {
            throw fail("MESSAGE_TOO_LONG");
        }
        Object resetValue = data.get("reset");
        if (data.containsKey("reset") && !(resetValue instanceof Boolean)) {
            throw fail("INVALID_MESSAGE");
        }
        if (!"text".equals(kind) && data.containsKey("reset")) {
            throw fail("INVALID_MESSAGE");
        }
        boolean reset = Boolean.TRUE.equals(resetValue);
        var route = routes.get(agent, c, t);
        if (route == null) {
            remember(agent, connection, c, t);
            route = routes.get(agent, c, t);
        }
        if (route == null
                || route.cancelled()
                || route.viewer() == null
                || !route.connection().equals(connection)) {
            return;
        }
        // The trigger sender sees both the reply and the thinking live, whether or not they own the Agent.
        String visible = kind.equals("text") ? "reply" : "thinking";
        push.user(
                route.viewer(),
                map(
                        "type",
                        "turnStream",
                        "data",
                        map(
                                "conversationId",
                                Long.toString(c),
                                "turnId",
                                Long.toString(t),
                                "agentId",
                                Long.toString(agent),
                                "triggerMessageId",
                                Long.toString(route.trigger()),
                                "streamType",
                                visible,
                                "streamSeq",
                                seq,
                                "operation",
                                reset ? "replace" : "append",
                                "text",
                                text)));
    }
}
