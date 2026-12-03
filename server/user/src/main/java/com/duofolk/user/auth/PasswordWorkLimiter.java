package com.duofolk.user.auth;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

public class PasswordWorkLimiter implements PasswordEncoder {
    private final Semaphore slots = new Semaphore(16, true);
    private final PasswordEncoder delegate;

    public PasswordWorkLimiter(PasswordEncoder delegate) {
        this.delegate = delegate;
    }

    @Override
    public String encode(CharSequence raw) {
        return run(() -> delegate.encode(raw));
    }

    @Override
    public boolean matches(CharSequence raw, String encoded) {
        return run(() -> delegate.matches(raw, encoded));
    }

    private <T> T run(Supplier<T> action) {
        try {
            slots.acquire();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ApiException(ErrorCode.UNAVAILABLE, "Password operation interrupted");
        }
        try {
            return action.get();
        } finally {
            slots.release();
        }
    }
}
