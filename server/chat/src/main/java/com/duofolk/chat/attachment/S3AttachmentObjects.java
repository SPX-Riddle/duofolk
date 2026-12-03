package com.duofolk.chat.attachment;

import com.duofolk.common.core.config.S3Properties;
import com.duofolk.common.storage.S3Clients;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.InputStream;
import java.nio.file.Path;

@Component
public class S3AttachmentObjects implements AttachmentObjects, AutoCloseable {
    private final S3Properties storage;
    private S3Client client;

    public S3AttachmentObjects(S3Properties storage) {
        this.storage = storage;
    }

    private synchronized S3Client client() {
        if (client == null) {
            client = S3Clients.create(storage);
        }
        return client;
    }

    public void put(String key, Path file) {
        client().putObject(
                        b -> b.bucket(storage.requiredBucket()).key(key).contentType("application/octet-stream"),
                        RequestBody.fromFile(file));
    }

    public InputStream get(String key) {
        return client().getObject(b -> b.bucket(storage.requiredBucket()).key(key));
    }

    public void delete(String key) {
        client().deleteObject(b -> b.bucket(storage.requiredBucket()).key(key));
    }

    public synchronized void close() {
        if (client != null) {
            client.close();
        }
    }
}
