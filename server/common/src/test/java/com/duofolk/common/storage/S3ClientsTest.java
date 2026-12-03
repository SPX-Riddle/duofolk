package com.duofolk.common.storage;

import com.duofolk.common.core.config.S3Properties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.sync.RequestBody;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class S3ClientsTest {
    @Test
    void anUploadSendsItsBodyWithoutWaitingForContinue() throws Exception {
        var expect = new AtomicReference<String>("not received");
        var received = new AtomicReference<Integer>();
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            expect.set(exchange.getRequestHeaders().getFirst("Expect"));
            received.set(exchange.getRequestBody().readAllBytes().length);
            exchange.getResponseHeaders().add("ETag", "\"etag\"");
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try (var client = S3Clients.create(new S3Properties(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "us-east-1",
                "access",
                "secret",
                "bucket",
                Duration.ofSeconds(2),
                Duration.ofSeconds(2),
                Duration.ofSeconds(5)))) {
            client.putObject(b -> b.bucket("bucket").key("object"), RequestBody.fromBytes(new byte[1024]));
        } finally {
            server.stop(0);
        }
        assertNull(expect.get());
        assertEquals(1024, received.get());
    }
}
