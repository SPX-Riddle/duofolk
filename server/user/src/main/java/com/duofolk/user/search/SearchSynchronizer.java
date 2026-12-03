package com.duofolk.user.search;

import com.duofolk.common.redis.TaskLeases;
import com.duofolk.user.UserSchedules;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scans the database for search index work; it repairs whatever the MQ wakeup missed. One replica runs it at a
 * time, the one holding its lease.
 */
@Component
public class SearchSynchronizer {
    private static final Logger LOG = LoggerFactory.getLogger(SearchSynchronizer.class);
    private final UserSearch search;
    private final MeterRegistry metrics;
    private final TaskLeases leases;

    public SearchSynchronizer(UserSearch search, MeterRegistry metrics, TaskLeases leases) {
        this.search = search;
        this.metrics = metrics;
        this.leases = leases;
    }

    @Scheduled(
            fixedDelay = UserSchedules.SEARCH_DELAY_MS,
            initialDelay = UserSchedules.SEARCH_INITIAL_DELAY_MS,
            scheduler = "userSearchScheduler")
    public void synchronize() {
        try {
            leases.run(UserSchedules.SEARCH_LEASE, search::synchronize);
        } catch (RuntimeException unavailable) {
            // The next run retries; index work stays in the database until it succeeds.
            LOG.warn("User search synchronization failed", unavailable);
            metrics.counter("user.search.sync.failures").increment();
        }
    }
}
