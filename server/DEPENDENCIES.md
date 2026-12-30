# Server dependency baseline

Validated on Java 25. Versions are pinned in the parent POM or its
imported BOMs; changing a baseline requires rerunning the compatibility tests.

| Dependency | Version | Declared license | Evidence |
|---|---|---|---|
| Spring Boot / Cloud / Gateway | 4.1.0 / 2025.1.4 / 5.0.4 | Apache-2.0 | Gateway starts with the Spring Cloud compatibility verifier enabled |
| Spring Framework | 7.0.9 | Apache-2.0 | MVC and reactive startup, two-service HTTP tests |
| Jackson | 3.1.7 | Apache-2.0 | UTC, enum, unknown-field, protocol and polymorphism tests |
| MyBatis-Plus Boot 4 starter | 3.5.18 | Apache-2.0 | Service startup and leased identifier configuration |
| RocketMQ Java client | 5.0.8 | Apache-2.0 | Real ordinary/FIFO/delayed sends and receives against 5.3.1 Local mode |
| Lettuce | 7.5.2.RELEASE | MIT | Valkey 9 rate limits, locks and pause/recovery |
| AWS SDK v2 | 2.31.70 | Apache-2.0 | Avatar and attachment SeaweedFS 3.97 PUT/GET byte round trips |
| Micrometer Tracing / OTel bridge | 1.7.0 | Apache-2.0 | W3C trace across two services |
| OpenTelemetry | 1.67.0 | Apache-2.0 | SDK initialization, optional OTLP HTTP exporter |
| logstash-logback-encoder | 9.0 | Apache-2.0 / MIT | Runtime JSON logging with redacted messages |
| Testcontainers | 1.21.3 | MIT | MySQL, Valkey, RocketMQ, Elasticsearch and SeaweedFS integration tests |

Security overrides retain the selected stack: Netty 4.2.17.Final, Tomcat 11.0.29,
Reactor Core 3.8.7, Spring Security Crypto 7.1.1, HttpClient 5.6.4,
HttpCore 5.4.3, Log4j 2.25.5, Bouncy Castle 1.85, Commons Compress 1.28.0
and Eclipse Parsson 1.1.9, together with the Framework/Jackson/OTel versions
above. The parent POM manages Parsson transitively through the Elasticsearch
Java client in common, user and chat.

Compatibility settings:

- Search uses Elasticsearch's HTTP API directly through the JDK client; no Jackson 2
  stack is added.
- With SeaweedFS 3.97, set `chunkedEncodingEnabled(false)` and
  `requestChecksumCalculation(WHEN_REQUIRED)` on AWS SDK S3 clients. The SDK's
  optional streaming checksum format is not decoded correctly by that server.
  `S3AvatarStoreIT` and `S3AttachmentObjectsIT` verify the uploaded bytes, not just
  HTTP status.
- RocketMQ Local mode advertises its own gRPC port. The Testcontainers fixture
  binds the same dynamically chosen port on host and container. Development
  services use the broker's container-network address. For IDE MQ integration,
  run the relevant test fixture or a broker with an explicitly reachable advertised
  address; forwarding only a randomly mapped proxy port is insufficient.

The Maven license plugin generates `target/generated-sources/license/THIRD-PARTY.txt`
for every module and fails on missing or non-allowlisted licenses. The allowlist
includes Apache, MIT, BSD, public domain, Eclipse licenses and the explicit
Classpath/Universal FOSS exception variants required by the selected dependency
stack. Dual-licensed Logback uses its EPL alternative. This is an explicit
repository dependency policy; it does not silently accept arbitrary GPL/AGPL.

CI exports the complete dependency tree of each Maven reactor module after verification,
including compile, runtime, provided, system and test scopes. `security/sbom.mjs` combines
those resolved trees into `target/security.bom.cdx.json`; it fails if a module inventory
is missing or malformed, or a version is unresolved. OSV-Scanner 2.7.1 scans that SBOM
without trying to resolve this project's unpublished internal modules through a public
registry. The scanner binary is SHA-256 verified, and scan failures or known advisories
fail CI. The SBOM, module inventories and scan report are uploaded with test reports.
Maven enforcer also rejects a second Jackson core/databind stack and checks dependency
convergence and Java 25.
