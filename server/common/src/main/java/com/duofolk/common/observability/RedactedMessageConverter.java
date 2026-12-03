package com.duofolk.common.observability;

import ch.qos.logback.classic.pattern.ClassicConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

public final class RedactedMessageConverter extends ClassicConverter {
    @Override
    public String convert(ILoggingEvent event) {
        if ("com.duofolk.user.mail.DevelopmentMailSender".equals(event.getLoggerName())
                && event.getMarkerList() != null
                && event.getMarkerList().stream().anyMatch(marker -> marker.contains("DEV_MAIL"))) {
            return SensitiveDataRedactor.redactSecrets(event.getFormattedMessage());
        }
        return SensitiveDataRedactor.redact(event.getFormattedMessage());
    }
}
