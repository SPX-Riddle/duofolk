package com.duofolk.user.account;

import com.duofolk.common.core.ApiException;
import com.duofolk.common.core.config.S3Properties;
import com.duofolk.common.test.DockerRequirement;
import com.duofolk.common.test.IntegrationContainers;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class S3AvatarStoreIT {
    @Test
    void realObjectStoreRoundTripAndDeletion() throws Exception {
        DockerRequirement.check();
        try (var s3 = IntegrationContainers.seaweedFs()) {
            s3.start();
            String endpoint = "http://" + s3.getHost() + ":" + s3.getMappedPort(8333);
            try (var admin = S3Client.builder()
                    .endpointOverride(URI.create(endpoint))
                    .region(Region.US_EAST_1)
                    .forcePathStyle(true)
                    .credentialsProvider(StaticCredentialsProvider.create(
                            AwsBasicCredentials.create("avatar-test", "avatar-test-secret")))
                    .build()) {
                admin.createBucket(b -> b.bucket("avatars"));
            }
            var storage = new S3Properties(
                    endpoint,
                    "us-east-1",
                    "avatar-test",
                    "avatar-test-secret",
                    "avatars",
                    Duration.ofSeconds(3),
                    Duration.ofSeconds(10),
                    Duration.ofSeconds(15));
            try (var store = new S3AvatarStore(storage)) {
                store.put("test.jpg", new byte[] {1, 2, 3});
                assertArrayEquals(new byte[] {1, 2, 3}, store.get("test.jpg"));
                store.delete("test.jpg");
                // Deleting an object that is already gone is not an error.
                store.delete("missing.jpg");
                assertThrows(ApiException.class, () -> store.get("test.jpg"));
            }
        }
    }
}
