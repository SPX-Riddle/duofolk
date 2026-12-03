package com.duofolk.chat.attachment;

import com.duofolk.common.core.config.S3Properties;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class S3AttachmentObjectsIT {
    @Test
    void realSeaweedFsStreamsBoundedFilesAndDeletesObjects() throws Exception {
        DockerRequirement.check();
        try (var s3 = IntegrationContainers.seaweedFs()) {
            s3.start();
            String endpoint = "http://" + s3.getHost() + ":" + s3.getMappedPort(8333);
            try (var admin = S3Client.builder()
                    .endpointOverride(URI.create(endpoint))
                    .region(Region.US_EAST_1)
                    .forcePathStyle(true)
                    .credentialsProvider(StaticCredentialsProvider.create(
                            AwsBasicCredentials.create("attachment-test", "attachment-secret")))
                    .build()) {
                admin.createBucket(b -> b.bucket("attachments"));
            }
            var storage = new S3Properties(
                    endpoint,
                    "us-east-1",
                    "attachment-test",
                    "attachment-secret",
                    "attachments",
                    Duration.ofSeconds(3),
                    Duration.ofSeconds(10),
                    Duration.ofSeconds(15));
            Path file = Files.createTempFile("attachment-test-", ".bin");
            byte[] body = new byte[20971520];
            new Random(7).nextBytes(body);
            Files.write(file, body);
            try (var store = new S3AttachmentObjects(storage)) {
                store.put("new-random-key", file);
                try (var stream = store.get("new-random-key")) {
                    assertArrayEquals(body, stream.readAllBytes());
                }
                store.delete("new-random-key");
                assertThrows(RuntimeException.class, () -> store.get("new-random-key"));
            } finally {
                Files.deleteIfExists(file);
            }
        }
    }
}
