package com.duofolk.common.mq;

import com.duofolk.common.mq.entity.BusinessTaskDO;
import com.duofolk.common.mq.entity.OutboxEventDO;
import com.duofolk.common.mq.mapper.BusinessTaskMapper;
import com.duofolk.common.mq.mapper.ConsumedEventMapper;
import com.duofolk.common.mq.mapper.OutboxEventMapper;
import org.slf4j.MDC;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Durable transport: an outbox row and one task per target. Call append/enumerate from the owning business
 * transaction; network calls happen only after claim has committed, and a task completes once the broker accepted
 * its send. The component is shared by every
 * service and wraps caller-supplied effects, so its own transactions are explicit.
 */
public class ReliableTasks {
    public record Delivery(
            String taskId,
            String eventId,
            String topic,
            String purpose,
            String target,
            String payload,
            String token,
            int attempts,
            String traceparent) {}

    private final OutboxEventMapper outbox;
    private final BusinessTaskMapper tasks;
    private final ConsumedEventMapper consumed;
    private final TransactionTemplate transactions;
    private final JsonMapper json;

    public ReliableTasks(
            OutboxEventMapper outbox,
            BusinessTaskMapper tasks,
            ConsumedEventMapper consumed,
            TransactionTemplate transactions,
            JsonMapper json) {
        this.outbox = outbox;
        this.tasks = tasks;
        this.consumed = consumed;
        this.transactions = transactions;
        this.json = json;
    }

    public void append(String topic, EventEnvelope<?> event, long generation) {
        requireTransaction();
        outbox.insertEvent(row(topic, event, generation));
    }

    /**
     * Appends events whose targets are all known now, already fully enumerated: one insert for the events and
     * one for their tasks, however many there are. Use {@link #enumerate} when targets come in pages.
     */
    public void appendEnumerated(
            String topic,
            List<? extends EventEnvelope<?>> events,
            String purpose,
            List<String> targets,
            long generation) {
        requireTransaction();
        if (events.isEmpty()) {
            return;
        }
        outbox.insertEnumerated(
                events.stream().map(event -> row(topic, event, generation)).toList());
        var pending = new ArrayList<BusinessTaskDO>();
        for (var event : events) {
            for (String target : targets) {
                var task = new BusinessTaskDO();
                task.setTaskId(UUID.randomUUID().toString());
                task.setPurpose(purpose);
                task.setTargetKey(target);
                task.setEventId(event.eventId());
                pending.add(task);
            }
        }
        if (!pending.isEmpty()) {
            tasks.insertPendingAll(pending);
        }
    }

    private OutboxEventDO row(String topic, EventEnvelope<?> event, long generation) {
        var row = new OutboxEventDO();
        row.setEventId(event.eventId());
        row.setTopic(topic);
        row.setEventType(event.type());
        row.setSchemaVersion(event.schemaVersion());
        row.setAggregateType(event.aggregateType());
        row.setAggregateId(event.aggregateId());
        row.setAggregateVersion(event.aggregateVersion());
        row.setPayload(json.writeValueAsString(event));
        row.setOccurredAt(event.occurredAt());
        row.setRecoveryGeneration(generation);
        row.setTraceparent(currentTraceparent());
        return row;
    }

    /** Persist each page and its cursor atomically. The owner must perform a final convergence scan. */
    public void enumerate(String eventId, String purpose, List<String> targets, String cursor, boolean complete) {
        requireTransaction();
        if (outbox.lockEvent(eventId) == null) {
            throw new EmptyResultDataAccessException("Unknown event " + eventId, 1);
        }
        for (String target : targets) {
            tasks.insertPending(UUID.randomUUID().toString(), purpose, target, eventId);
        }
        outbox.setEnumeration(eventId, cursor, complete);
    }

    /** Claims commit before any network call, so a crash only delays the delivery. */
    public List<Delivery> claim(int limit, Duration lease, long generation) {
        if (limit < 1 || limit > 1000 || lease.isNegative() || lease.isZero()) {
            throw new IllegalArgumentException("Invalid claim bounds");
        }
        return transactions.execute(status -> {
            var deliveries = tasks.lockDue(generation, limit).stream()
                    .map(row -> new Delivery(
                            row.getTaskId(),
                            row.getEventId(),
                            row.getTopic(),
                            row.getPurpose(),
                            row.getTargetKey(),
                            row.getPayload(),
                            UUID.randomUUID().toString(),
                            row.getAttempts() + 1,
                            row.getTraceparent()))
                    .toList();
            for (var delivery : deliveries) {
                tasks.claim(delivery.taskId(), delivery.token(), lease.toMillis() * 1000);
            }
            return deliveries;
        });
    }

    /**
     * The broker accepted the send, which completes the task: the consumer acknowledges the message only after
     * committing its effects, so the broker delivers it again until then (09 section 5.5).
     */
    public void sent(Delivery delivery) {
        tasks.completeClaimed(delivery.taskId(), delivery.token());
    }

    /** The send failed; the task is claimed again after the delay. */
    public void retry(Delivery delivery, Duration delay) {
        tasks.release(delivery.taskId(), delivery.token(), delay.toMillis() * 1000);
    }

    /** Completes a task from a business receipt, in the transaction of the receipt's local effects. */
    public void receipt(String taskId) {
        requireTransaction();
        tasks.complete(taskId);
    }

    /** Destination deduplication and the caller's business effect share one local transaction. */
    public boolean consume(String consumer, String eventId, String target, Runnable effect) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            try {
                consumed.insertConsumed(consumer, eventId, target);
            } catch (DuplicateKeyException duplicate) {
                return false;
            }
            effect.run();
            return true;
        }));
    }

    /** The owner supplies a recovery-safe watermark, never a fixed global retention age. */
    public int cleanCompletedBefore(Instant safeWatermark, long generation) {
        return transactions.execute(status -> {
            List<String> events = outbox.lockCleanable(generation, safeWatermark);
            for (String id : events) {
                tasks.deleteForEvent(id);
                outbox.deleteEvent(id);
            }
            return events.size();
        });
    }

    public long pendingCount() {
        return tasks.countOpen();
    }

    private static String currentTraceparent() {
        String trace = MDC.get("traceId");
        String span = MDC.get("spanId");
        if (trace == null || span == null) {
            return null;
        }
        return "00-" + trace + "-" + span + "-01";
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Reliable writes require the owning business transaction");
        }
    }
}
