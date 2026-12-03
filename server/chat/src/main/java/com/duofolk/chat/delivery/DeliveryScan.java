package com.duofolk.chat.delivery;

import com.duofolk.chat.connection.ConnectionPush;
import com.duofolk.chat.delivery.mapper.AgentLastOnlineMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static com.duofolk.chat.delivery.DeliveryValues.RESEND_SECONDS;

/** The periodic scans that end every stuck turn state. Each step is idempotent across replicas. */
final class DeliveryScan {
    private static final Logger LOG = LoggerFactory.getLogger(DeliveryScan.class);
    private final DeliveryWorker worker;
    private final ConversationTurns turns;
    private final AgentLastOnlineMapper lastOnline;
    private final ConnectionPush push;
    private final MeterRegistry metrics;
    private final Clock clock;
    private final long offlineGraceSeconds;
    private final Map<Long, Instant> woken = new ConcurrentHashMap<>();

    DeliveryScan(
            DeliveryWorker worker,
            ConversationTurns turns,
            AgentLastOnlineMapper lastOnline,
            ConnectionPush push,
            MeterRegistry metrics,
            Clock clock,
            long offlineGraceSeconds) {
        this.worker = worker;
        this.turns = turns;
        this.lastOnline = lastOnline;
        this.push = push;
        this.metrics = metrics;
        this.clock = clock;
        this.offlineGraceSeconds = offlineGraceSeconds;
    }

    void run() {
        endInterrupted();
        expireOffline();
        Instant now = clock.instant();
        var due = turns.unconfirmedStops(now.minusSeconds(RESEND_SECONDS)).stream()
                .filter(row -> {
                    var last = worker.lastStop(row.getAgentId(), row.getConversationId(), row.getTurnId());
                    return last == null || last.isBefore(now.minusSeconds(RESEND_SECONDS));
                })
                .toList();
        if (!due.isEmpty()) {
            try {
                worker.resendStops(due);
            } catch (RuntimeException failure) {
                worker.failed(
                        "control",
                        due.getFirst().getConversationId(),
                        due.getFirst().getTurnId(),
                        failure);
            }
        }
        worker.forgetStopsBefore(now.minusSeconds(3600));
        wakeQueued(now);
        woken.values().removeIf(at -> at.isBefore(now.minusSeconds(60)));
    }

    /** Signals the connected Agents with queued turns; whose connections there are is read once for all. */
    private void wakeQueued(Instant now) {
        var candidates = turns.queuedAgents().stream()
                .filter(agent -> {
                    var last = woken.get(agent);
                    return last == null || !last.isAfter(now.minusSeconds(5));
                })
                .toList();
        if (candidates.isEmpty()) {
            return;
        }
        Set<Long> online;
        try {
            online = push.online(candidates);
        } catch (RuntimeException failure) {
            LOG.warn("Delivery signals to {} agents failed", candidates.size(), failure);
            metrics.counter("chat.delivery.failures", "stage", "signal").increment();
            return;
        }
        for (long agent : candidates) {
            if (!online.contains(agent)) {
                continue;
            }
            try {
                woken.put(agent, now);
                push.deliveryAvailable(agent);
            } catch (RuntimeException failure) {
                // The next scan signals the Agent again.
                LOG.warn("Delivery signal to agent {} failed", agent, failure);
                metrics.counter("chat.delivery.failures", "stage", "signal").increment();
            }
        }
    }

    /** Ends turns left running by a restored backup; ChatRetention applies thinking retention. */
    private void endInterrupted() {
        for (var key : turns.interrupted()) {
            turns.endInterrupted(key.getConversationId(), key.getTurnId());
        }
    }

    /** A turn waiting while its Agent stays offline for the grace period is never sent. */
    private void expireOffline() {
        Instant cutoff = clock.instant().minusSeconds(offlineGraceSeconds);
        var waiting = turns.waiting(cutoff);
        if (waiting.isEmpty()) {
            return;
        }
        var agents = new LinkedHashSet<Long>();
        waiting.forEach(row -> agents.add(row.getAgentId()));
        var online = push.online(agents);
        var offline = agents.stream().filter(agent -> !online.contains(agent)).toList();
        var offlineSince = new HashMap<Long, Instant>();
        if (!offline.isEmpty()) {
            lastOnline.selectAll(offline).forEach(row -> offlineSince.put(row.getAgentId(), row.getObservedAt()));
        }
        for (var row : waiting) {
            long agent = row.getAgentId();
            if (online.contains(agent)) {
                continue;
            }
            Instant since = offlineSince.getOrDefault(agent, Instant.EPOCH);
            Instant start = since.isAfter(row.getCreatedAt()) ? since : row.getCreatedAt();
            if (!start.isAfter(cutoff)) {
                try {
                    turns.undelivered(row.getConversationId(), row.getTurnId());
                } catch (RuntimeException failure) {
                    worker.failed("offline", row.getConversationId(), row.getTurnId(), failure);
                }
            }
        }
    }
}
