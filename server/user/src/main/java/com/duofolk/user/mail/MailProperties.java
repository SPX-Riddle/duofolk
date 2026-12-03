package com.duofolk.user.mail;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Outgoing mail settings ({@code duofolk.mail.*}); an empty host selects the development sender. */
@ConfigurationProperties("duofolk.mail")
public record MailProperties(String host, int port, String user, String password, boolean starttls, String from) {
    @Override
    public String toString() {
        return "MailProperties[host=" + host + ", port=" + port + ", user=" + user + "]";
    }
}
