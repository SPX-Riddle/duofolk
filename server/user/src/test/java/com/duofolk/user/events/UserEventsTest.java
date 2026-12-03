package com.duofolk.user.events;

import com.duofolk.common.mq.EventEnvelope;
import com.duofolk.common.mq.ReliableTasks;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UserEventsTest {
    private final AtomicInteger published = new AtomicInteger();

    @AfterEach
    void clear() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void anEventIsPublishedRightAfterItsTransactionCommitsAndNotAfterARollback() {
        var events = events();
        begin();
        events.emit("FriendAdded", "user", 1, 2, Map.of());
        events.emit("FriendRequestAccepted", "friendRequest", 3, 2, Map.of());
        assertEquals(0, published.get(), "nothing is sent before the commit");
        complete(TransactionSynchronization.STATUS_COMMITTED);
        assertEquals(2, published.get());

        begin();
        events.emit("FriendAdded", "user", 1, 3, Map.of());
        complete(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertEquals(2, published.get());
    }

    private UserEvents events() {
        var tasks = new ReliableTasks(null, null, null, null, null) {
            @Override
            public void appendEnumerated(
                    String topic,
                    List<? extends EventEnvelope<?>> events,
                    String purpose,
                    List<String> targets,
                    long generation) {}
        };
        var events = new UserEvents(tasks, 0, "account-events");
        var publisher = new AccountEventPublisher(events, null, new SimpleMeterRegistry(), 0) {
            @Override
            public void publishSoon() {
                published.incrementAndGet();
            }
        };
        events.setPublisher(new StaticListableBeanFactory(Map.of("publisher", publisher))
                .getBeanProvider(AccountEventPublisher.class));
        return events;
    }

    private static void begin() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    private static void complete(int status) {
        var synchronizations = TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
        for (var synchronization : synchronizations) {
            if (status == TransactionSynchronization.STATUS_COMMITTED) {
                synchronization.afterCommit();
            }
            synchronization.afterCompletion(status);
        }
    }
}
