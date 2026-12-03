package com.duofolk.common.observability;

import ch.qos.logback.classic.pattern.ThrowableProxyConverter;
import ch.qos.logback.classic.spi.IThrowableProxy;

/** Stack traces carry exception messages, so they get the same redaction as log messages. */
public final class RedactedThrowableConverter extends ThrowableProxyConverter {
    @Override
    protected String throwableProxyToString(IThrowableProxy proxy) {
        return SensitiveDataRedactor.redact(super.throwableProxyToString(proxy));
    }
}
