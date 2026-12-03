package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.ErrorCode;
import com.duofolk.common.core.config.S3Properties;
import com.duofolk.common.core.protocol.ProtocolError;
import com.duofolk.common.storage.S3Clients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

@Component
public class S3AvatarStore implements AvatarStore, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(S3AvatarStore.class);
    private final S3Properties storage;
    private S3Client client;

    public S3AvatarStore(S3Properties storage) {
        this.storage = storage;
    }

    private synchronized S3Client client() {
        if (client == null) {
            client = S3Clients.create(storage);
        }
        return client;
    }

    public void put(String key, byte[] bytes) {
        try {
            client().putObject(
                            b -> b.bucket(storage.requiredBucket())
                                    .key(key)
                                    .contentType(AvatarService.contentType(key)),
                            RequestBody.fromBytes(bytes));
        } catch (SdkException | IllegalStateException e) {
            throw unavailable(e);
        }
    }

    public byte[] get(String key) {
        try {
            return client().getObjectAsBytes(
                            b -> b.bucket(storage.requiredBucket()).key(key))
                    .asByteArray();
        } catch (NoSuchKeyException e) {
            throw AccountAccess.fail(ProtocolError.NOT_FOUND, "Avatar not found");
        } catch (SdkException | IllegalStateException e) {
            throw unavailable(e);
        }
    }

    public void delete(String key) {
        try {
            client().deleteObject(b -> b.bucket(storage.requiredBucket()).key(key));
        } catch (SdkException | IllegalStateException e) {
            throw unavailable(e);
        }
    }

    /** Missing storage settings and storage errors both leave avatars unavailable; the log tells them apart. */
    private static ApiException unavailable(RuntimeException cause) {
        LOG.warn("Avatar storage request failed", cause);
        return new ApiException(ErrorCode.UNAVAILABLE, "Avatar storage is temporarily unavailable");
    }

    public synchronized void close() {
        if (client != null) {
            client.close();
        }
    }
}
