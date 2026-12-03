package com.duofolk.user.account;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public final class InMemoryUserAccountRepository implements UserAccountRepository {
    private final Map<Long, UserAccount> accounts = new ConcurrentHashMap<>();

    @Override
    public boolean existsByEmail(String email) {
        return accounts.values().stream().anyMatch(account -> account.email().equals(email));
    }

    @Override
    public Optional<UserAccount> findByEmail(String email) {
        return accounts.values().stream()
                .filter(account -> account.email().equals(email))
                .findFirst();
    }

    @Override
    public Optional<UserAccount> findById(long id) {
        return Optional.ofNullable(accounts.get(id));
    }

    @Override
    public Optional<UserAccount> lockById(long id) {
        return findById(id);
    }

    @Override
    public Optional<UserAccount> lockAmong(long id, Collection<Long> others) {
        return findById(id);
    }

    @Override
    public Optional<LockedAccount> lockByEmail(String email) {
        return findByEmail(email).map(account -> new LockedAccount(account, false));
    }

    @Override
    public boolean hasPendingAuthentication(long id) {
        return false;
    }

    @Override
    public void insert(UserAccount account) {
        if (existsByEmail(account.email())) {
            throw new IllegalStateException("email already exists");
        }
        accounts.put(account.id(), account);
    }
}
