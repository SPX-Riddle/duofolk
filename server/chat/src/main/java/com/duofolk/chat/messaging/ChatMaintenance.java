package com.duofolk.chat.messaging;

import com.duofolk.chat.ChatSchedules;
import com.duofolk.chat.attachment.AttachmentService;
import com.duofolk.chat.connection.PresenceService;
import com.duofolk.chat.events.AccountLifecycleEffects;
import com.duofolk.chat.search.MessageSearch;
import com.duofolk.common.redis.LockedTask;
import com.duofolk.common.redis.TaskLeases;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Database scans and cleanup that keep chat state converging after crashes and lost signals. The fanout and search
 * scans run on the replica holding their lease; the lifecycle and presence scans claim their work item by item, so
 * every replica runs them; the cleanup takes a lock for each run.
 */
@Component
public class ChatMaintenance {
    private static final Logger LOG = LoggerFactory.getLogger(ChatMaintenance.class);
    private static final Duration SEARCH_FAILURE_LOG_INTERVAL = Duration.ofMinutes(1);
    private final MessageFanout fanout;
    private final MessageSearch search;
    private final ChatRetention retention;
    private final AttachmentService attachments;
    private final AccountLifecycleEffects lifecycle;
    private final PresenceService presence;
    private final LockedTask locks;
    private final TaskLeases leases;
    private Instant searchFailingSince;
    private Instant searchFailureLogged;

    public ChatMaintenance(
            MessageFanout fanout,
            MessageSearch search,
            ChatRetention retention,
            AttachmentService attachments,
            AccountLifecycleEffects lifecycle,
            PresenceService presence,
            LockedTask locks,
            TaskLeases leases) {
        this.fanout = fanout;
        this.search = search;
        this.retention = retention;
        this.attachments = attachments;
        this.lifecycle = lifecycle;
        this.presence = presence;
        this.locks = locks;
        this.leases = leases;
    }

    @Scheduled(
            fixedDelay = ChatSchedules.FANOUT_SCAN_DELAY_MS,
            initialDelay = ChatSchedules.FANOUT_SCAN_DELAY_MS,
            scheduler = "chatFanoutScheduler")
    public void fanout() {
        leases.run(ChatSchedules.FANOUT_LEASE, fanout::scan);
    }

    @Scheduled(
            fixedDelay = ChatSchedules.SCAN_DELAY_MS,
            initialDelay = ChatSchedules.SEARCH_INITIAL_DELAY_MS,
            scheduler = "chatSearchScheduler")
    public void search() {
        try {
            if (!leases.run(ChatSchedules.SEARCH_LEASE, search::synchronize)) {
                return;
            }
        } catch (RuntimeException failure) {
            searchFailed(failure, Instant.now());
            return;
        }
        searchSucceeded(Instant.now());
    }

    void searchSucceeded(Instant now) {
        if (searchFailingSince != null) {
            LOG.info(
                    "Search indexing recovered after {} s",
                    Duration.between(searchFailingSince, now).toSeconds());
            searchFailingSince = null;
        }
    }

    /** The scan runs every second; an outage is logged when it starts and then once a minute. */
    void searchFailed(RuntimeException failure, Instant now) {
        if (searchFailingSince == null) {
            searchFailingSince = now;
            searchFailureLogged = now;
            LOG.warn("Search indexing is unavailable and will be retried", failure);
        } else if (!now.isBefore(searchFailureLogged.plus(SEARCH_FAILURE_LOG_INTERVAL))) {
            searchFailureLogged = now;
            LOG.warn(
                    "Search indexing has been unavailable for {} s: {}",
                    Duration.between(searchFailingSince, now).toSeconds(),
                    failure.toString());
        }
    }

    @Scheduled(
            fixedDelay = ChatSchedules.CLEANUP_DELAY_MS,
            initialDelay = ChatSchedules.CLEANUP_DELAY_MS,
            scheduler = "chatCleanupScheduler")
    public void cleanup() {
        locks.run("chat:lock:cleanup", ChatSchedules.CLEANUP_LOCK, () -> {
            retention.clean();
            attachments.clean();
        });
    }

    @Scheduled(
            fixedDelay = ChatSchedules.SCAN_DELAY_MS,
            initialDelay = ChatSchedules.SCAN_DELAY_MS,
            scheduler = "chatLifecycleScheduler")
    public void lifecycle() {
        lifecycle.scan();
        presence.scan();
    }
}
