package com.duofolk.user.account;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Deletes avatar files no account points at any more, off the request path. A file left behind by a failed delete or
 * a stopped process is pointed at by nobody and harms nothing, so nothing records or retries it.
 */
@Component
public class AvatarFiles {
    private static final Logger LOG = LoggerFactory.getLogger(AvatarFiles.class);
    private final AvatarStore storage;

    public AvatarFiles(AvatarStore storage) {
        this.storage = storage;
    }

    /** Deletes the file once the transaction that stopped pointing at it commits. */
    public void deleteAfterCommit(String key) {
        if (key == null) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("An avatar file is released inside the transaction that releases it");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteSoon(key);
            }
        });
    }

    public void deleteSoon(String key) {
        Thread.ofVirtual().name("avatar-delete").start(() -> {
            try {
                storage.delete(key);
            } catch (RuntimeException failure) {
                LOG.warn("Avatar file {} was not deleted", key, failure);
            }
        });
    }
}
