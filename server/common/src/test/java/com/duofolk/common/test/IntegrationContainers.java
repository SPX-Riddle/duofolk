package com.duofolk.common.test;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.elasticsearch.ElasticsearchContainer;
import org.testcontainers.images.builder.Transferable;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;

public final class IntegrationContainers {
    private IntegrationContainers() {}

    public static MySQLContainer<?> mysql() {
        return new MySQLContainer<>(ContainerCatalog.MYSQL)
                .withDatabaseName("duofolk_test")
                .withUsername("test")
                .withPassword("test");
    }

    public static GenericContainer<?> valkey() {
        return new GenericContainer<>(ContainerCatalog.VALKEY).withExposedPorts(6379);
    }

    public static GenericContainer<?> rocketMq() {
        // Local-mode RocketMQ advertises its gRPC port, so host and container ports must match.
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot reserve an MQ test port", failure);
        }
        var container = new GenericContainer<>(ContainerCatalog.ROCKETMQ_NAMESERVER)
                .withEnv("JAVA_OPT_EXT", "-Xms128m -Xmx256m -Xmn64m")
                .withCopyToContainer(
                        Transferable.of("{\"enableACL\":true,\"grpcServerPort\":" + port + "}"), "/tmp/proxy.json")
                .withCopyToContainer(
                        Transferable.of("accounts:\n  - accessKey: integration-access\n    secretKey: "
                                + "integration-secret\n    admin: true\n    defaultTopicPerm: "
                                + "PUB|SUB\n    defaultGroupPerm: SUB\n"),
                        "/home/rocketmq/rocketmq-5.3.1/conf/plain_acl.yml")
                .withCopyToContainer(
                        Transferable.of("accessKey: integration-access\nsecretKey: integration-secret\n"),
                        "/home/rocketmq/rocketmq-5.3.1/conf/tools.yml")
                .withCommand("sh", "-c", """
                printf 'aclEnable=true\nbrokerIP1=127.0.0.1\ntimerWheelEnable=true\n\
                autoCreateTopicEnable=false\n' > /tmp/broker.conf
                sh mqnamesrv &
                sh mqbroker --enable-proxy -n localhost:9876 -c /tmp/broker.conf -pc /tmp/proxy.json
                """)
                .withExposedPorts(port)
                .waitingFor(Wait.forLogMessage(".*rocketmq-proxy startup successfully.*", 1))
                .withStartupTimeout(Duration.ofMinutes(2));
        container.setPortBindings(List.of(port + ":" + port));
        return container;
    }

    /**
     * A started cluster: the one at {@code DUOFOLK_IT_ES_URL} (with {@code DUOFOLK_IT_ES_USER} and
     * {@code DUOFOLK_IT_ES_PASSWORD}) when set, for machines whose Docker cannot run Elasticsearch, otherwise a
     * container.
     */
    public static TestSearchCluster elasticsearch() {
        String url = System.getenv("DUOFOLK_IT_ES_URL");
        if (url != null && !url.isBlank()) {
            return TestSearchCluster.shared(
                    url, System.getenv("DUOFOLK_IT_ES_USER"), System.getenv("DUOFOLK_IT_ES_PASSWORD"));
        }
        DockerRequirement.check();
        return TestSearchCluster.started(new ElasticsearchContainer(ContainerCatalog.ELASTICSEARCH)
                .withEnv("xpack.security.enabled", "false")
                .withEnv("ES_JAVA_OPTS", "-Xms256m -Xmx256m"));
    }

    public static GenericContainer<?> seaweedFs() {
        return new GenericContainer<>(ContainerCatalog.SEAWEEDFS)
                .withCommand("server", "-s3", "-dir=/data", "-volume.max=32", "-master.volumeSizeLimitMB=64")
                .withCopyToContainer(
                        Transferable.of("[master.volume_growth]\ncopy_1=1\n"), "/etc/seaweedfs/master.toml")
                .withExposedPorts(8333, 9333);
    }
}
