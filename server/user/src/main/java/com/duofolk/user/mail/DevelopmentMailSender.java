package com.duofolk.user.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MarkerFactory;

public class DevelopmentMailSender implements MailDelivery {
    private static final Logger LOG = LoggerFactory.getLogger(DevelopmentMailSender.class);

    public DevelopmentMailSender() {
        LOG.warn("SMTP is not configured: DEV-MAIL exposes verification codes in local logs");
    }

    @Override
    public void send(String email, String purpose, String code, String language) {
        LOG.warn(MarkerFactory.getMarker("DEV_MAIL"), "DEV-MAIL to={} purpose={} code={}", email, purpose, code);
    }

    @Override
    public boolean development() {
        return true;
    }
}
