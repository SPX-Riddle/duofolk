package com.duofolk.user.mail;

public interface MailDelivery {
    void send(String email, String purpose, String code, String language);

    boolean development();
}
