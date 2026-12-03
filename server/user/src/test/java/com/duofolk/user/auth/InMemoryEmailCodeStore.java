package com.duofolk.user.auth;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public final class InMemoryEmailCodeStore implements EmailCodeService.EmailCodeStore {
    private final Map<String, EmailCodeService.Entry> entries = new ConcurrentHashMap<>();

    @Override
    public void put(EmailCodeService.Entry entry) {
        entries.put(key(entry.email(), entry.purpose()), entry);
    }

    @Override
    public Optional<EmailCodeService.Entry> get(String email, String purpose) {
        return Optional.ofNullable(entries.get(key(email, purpose)));
    }

    @Override
    public void delete(String email, String purpose) {
        entries.remove(key(email, purpose));
    }

    private static String key(String email, String purpose) {
        return email + "\n" + purpose;
    }
}
