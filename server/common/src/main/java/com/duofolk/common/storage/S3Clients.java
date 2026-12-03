package com.duofolk.common.storage;

import com.duofolk.common.core.config.S3Properties;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.util.Objects;

/** One S3 client setup for every service; it also works with S3-compatible stores such as SeaweedFS. */
public final class S3Clients {
    private S3Clients() {}

    /**
     * The SDK sends uploads with {@code Expect: 100-continue}, which waits one round trip for the store before the
     * body. That only saves bandwidth when a large body would be refused; our objects are at most 20 MiB and go to
     * our own store, so the body is sent at once. Client interceptors run after the SDK's own.
     */
    private static final ExecutionInterceptor SEND_BODY_AT_ONCE = new ExecutionInterceptor() {
        @Override
        public SdkHttpRequest modifyHttpRequest(
                Context.ModifyHttpRequest context, ExecutionAttributes executionAttributes) {
            return context.httpRequest().toBuilder().removeHeader("Expect").build();
        }
    };

    public static S3Client create(S3Properties storage) {
        return S3Client.builder()
                .endpointOverride(URI.create(storage.requiredEndpoint()))
                .region(Region.of(storage.requiredRegion()))
                // Compatible stores address buckets by path, not by host name.
                .forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(storage.requiredAccessKey(), storage.requiredSecretKey())))
                .serviceConfiguration(c -> c.chunkedEncodingEnabled(false))
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .httpClientBuilder(UrlConnectionHttpClient.builder()
                        .connectionTimeout(
                                Objects.requireNonNull(storage.connectTimeout(), "duofolk.s3.connect-timeout"))
                        .socketTimeout(Objects.requireNonNull(storage.socketTimeout(), "duofolk.s3.socket-timeout")))
                .overrideConfiguration(c -> c.apiCallTimeout(
                                Objects.requireNonNull(storage.apiCallTimeout(), "duofolk.s3.api-call-timeout"))
                        .addExecutionInterceptor(SEND_BODY_AT_ONCE))
                .build();
    }
}
