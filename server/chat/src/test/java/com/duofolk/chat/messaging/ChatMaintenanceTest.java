package com.duofolk.chat.messaging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChatMaintenanceTest {
    @Test
    void aSearchOutageIsLoggedOnceAMinuteAndItsEndOnce() {
        var logger = (Logger) LoggerFactory.getLogger(ChatMaintenance.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            var maintenance = new ChatMaintenance(null, null, null, null, null, null, null, null);
            var failure = new IllegalStateException("unreachable");
            var start = Instant.parse("2026-11-23T00:00:00Z");
            for (int second = 0; second < 150; second++) {
                maintenance.searchFailed(failure, start.plusSeconds(second));
            }
            maintenance.searchSucceeded(start.plusSeconds(150));
            maintenance.searchSucceeded(start.plusSeconds(151));

            assertEquals(
                    List.of(Level.WARN, Level.WARN, Level.WARN, Level.INFO),
                    appender.list.stream().map(ILoggingEvent::getLevel).toList());
            assertEquals(
                    "Search indexing recovered after 150 s",
                    appender.list.getLast().getFormattedMessage());
        } finally {
            logger.detachAppender(appender);
        }
    }
}
