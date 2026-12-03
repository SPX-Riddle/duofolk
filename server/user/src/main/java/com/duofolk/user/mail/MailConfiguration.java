package com.duofolk.user.mail;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSenderImpl;

@Configuration
@EnableConfigurationProperties(MailProperties.class)
public class MailConfiguration {
    @Bean
    MailDelivery mailDelivery(MailProperties mail) {
        String host = mail.host() == null ? "" : mail.host().trim();
        if (host.isEmpty()) {
            return new DevelopmentMailSender();
        }
        int port = mail.port();
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("duofolk.mail.port must be 1..65535");
        }
        var sender = new JavaMailSenderImpl();
        sender.setHost(host);
        sender.setPort(port);
        sender.setDefaultEncoding("UTF-8");
        sender.setUsername(mail.user());
        sender.setPassword(mail.password());
        var properties = sender.getJavaMailProperties();
        String username = mail.user();
        properties.setProperty("mail.smtp.auth", Boolean.toString(username != null && !username.isBlank()));
        properties.setProperty("mail.smtp.starttls.enable", Boolean.toString(mail.starttls()));
        properties.setProperty("mail.smtp.starttls.required", Boolean.toString(mail.starttls()));
        properties.setProperty("mail.smtp.connectiontimeout", "10000");
        properties.setProperty("mail.smtp.timeout", "10000");
        properties.setProperty("mail.smtp.writetimeout", "10000");
        return new SmtpMailSender(sender, mail.from());
    }

    @Bean
    HealthIndicator mailMode(MailDelivery mail) {
        return () -> Health.up().withDetail("development", mail.development()).build();
    }
}
