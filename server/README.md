# duofolk server

Java 25 and Spring Boot 4. `pom.xml` is the parent of five Maven modules; each service module
builds one executable jar and has its own `Dockerfile`.

| Module | Package | Contents |
|--------|---------|----------|
| `common` | `com.duofolk.common` | Shared library: protocol constants, response envelope and errors, configuration, web, data, Redis, MQ and observability support. Test helpers ship in its test-jar. |
| `gateway` | `com.duofolk.gateway` | Public entry: routing, authentication, WebSocket proxy |
| `user` | `com.duofolk.user` | Accounts, sessions, friends, Agents, search, mail |
| `chat` | `com.duofolk.chat` | Conversations, messages, delivery, attachments; the WebSocket server runs in the same process |
| `admin` | `com.duofolk.admin` | Administrator accounts and management operations |

`sql/` holds the schema of each service database (`user.sql`, `chat.sql`, `admin.sql`).
Deployments run these files when they create the databases; integration tests load them the same
way. Until the first public release, a schema change appends dated `ALTER` statements with their
reason to the end of the file, as described in its header.

## Code layout

Each feature package holds its service classes and, where it owns tables, `entity` (one `XxxDO` per
table), `mapper` (one MyBatis-Plus `XxxMapper` per table) and `model` (enums stored as their protocol
strings through `@EnumValue`). Simple single-table access uses `BaseMapper` and Lambda wrappers; locking
reads, upserts, conditional updates and joins are written in `src/main/resources/mapper/<feature>/*.xml`
with explicit column lists. Services never build SQL in Java.

A method whose whole body is one transaction is annotated `@Transactional`. Where account calls,
pushes or object storage must stay outside the transaction, or one operation commits in several
steps, the class uses a `TransactionTemplate` and says why; chat reaches its templates through
`ConversationStore.transactions()`. Spring-managed classes are not `final`, so they can be proxied.

Controllers declare their path prefix with a class-level `@RequestMapping`. Request and response
records live in the feature's `dto` package; request bodies are `@Valid`, and common's
`CommonExceptionHandler` turns validation, malformed input and storage failures into protocol error
codes. Controllers return `ApiResponses.ok(...)`.

Classes are components with constructor injection; `@Bean` methods only assemble third-party
objects or beans that depend on a condition. Tunable values come from `application.yml` through
`@ConfigurationProperties` records (for example `ChatProperties`) or `@Value` constructor
parameters, and their defaults are written only there. That includes RocketMQ topics and consumer
groups (`duofolk.rocketmq.*`), object storage and internal HTTP timeouts. Each service lists its
scheduled tasks, their intervals and watchdog limits in one class (`UserSchedules`,
`ChatSchedules`, `AdminSchedules`).

Every caught exception is either rethrown, translated, or logged with its stack trace; client
input errors are logged at debug level.

## Build and test

```sh
./server/mvnw -f server/pom.xml verify
./server/mvnw -f server/pom.xml -pl chat -am verify   # one service and what it needs
docker build -f server/chat/Dockerfile server          # one service image
```

`verify` runs unit tests and Testcontainers integration tests (Docker required; without Docker
they are skipped, which is not integration evidence) and enforces JDK 25, dependency convergence
and the dependency license allowlist. CI also scans the dependencies for known vulnerabilities.
See [DEPENDENCIES.md](DEPENDENCIES.md) for the tested client versions.

## Configuration

Each service reads `application.yml` (shared settings), plus `application-dev.yml` for local
development or `application-prod.yml` in containers (the image sets `SPRING_PROFILES_ACTIVE=prod`).
Code reads settings with `@ConfigurationProperties` or `@Value`; every setting has a
`duofolk.*` key whose value can be overridden by the environment variable named in the file.
In production, `BASE_PATH` follows the path of `PUBLIC_BASE_URL`, and secrets have no defaults.

To run a service from an IDE, start the middleware containers with `COMPOSE_PROFILES=middleware` from `deploy/selfhost/`, then run the service with the `dev` Spring profile and matching environment variables.

`INTERNAL_SECRET` is required and must contain at least 32 UTF-8 bytes. The optional
`INTERNAL_SECRET_PREVIOUS` has the same minimum. Rotate service keys by preparing
all replicas to verify old/new keys, switching signers, then removing the old key.
`DISPLAY_TIME_ZONE` defaults to `Asia/Shanghai`; MySQL sessions and wire timestamps
remain UTC. `MAX_TEXT_CODE_POINTS`, `MAX_FILE_BYTES` and
`WEB_SYNC_INTERVAL_SECONDS` are validated against the protocol limits at startup.
Agent turns use two limits, each 60 to 86400 seconds: `OFFLINE_GRACE_SECONDS`
(default 600) ends a waiting turn after its Agent stayed offline that long, and
`TURN_IDLE_TIMEOUT_SECONDS` (default 600) is sent to connectors as the runtime
inactivity limit. There is no total execution limit. `OTLP_TRACES_ENDPOINT` enables
trace export; without it no exporter is created.

Readiness requires each service's actual foundational dependencies: database
and worker lease for MVC services, plus the WebSocket listener for
chat. Liveness does not depend on middleware. Redis/MQ/ES outages do not globally
remove healthy chat instances; affected business capabilities must fail according
to their module's authentication and recovery rules.

The gateway routes user and chat HTTP requests through a credential
policy and a signed internal authentication call. `USER_SERVICE_URL` and
`CHAT_SERVICE_URL` are service origins; `BASE_PATH` is preserved on downstream
requests. `PUBLIC_BASE_URL` supplies the allowed origin for cookie-authenticated
writes. `TRUSTED_PROXY_IPS` is an optional comma-separated list of explicit
ingress IP addresses; forwarded addresses from other peers are discarded.
Agent credentials are checked against the user writer database on every request.

Human sessions now use Redis only (`REDIS_URL`), with hashed credential lookup
and atomic per-account authorization. Missing keys require login; Redis failures
return 503 without deleting cookies. Login holds the account row lock, while
registration commits before session issuance. `auth_mutation` records prepared,
committed and completed revocations; the dedicated recovery task runs every five
seconds and can abort an uncommitted intent after thirty seconds. Redis mutation
receipts prevent delayed commands from reapplying an aborted or completed change.
Active HTTP use renews existing sessions; passive reads and ticket issuance do
not. See `protocol/http/README.md` for the optional explicit-read activity hint.

Email codes and one-use connection tickets now use Redis. SMTP is configured by
`SMTP_HOST`, `SMTP_PORT`, `SMTP_USER`, `SMTP_PASSWORD`, `SMTP_FROM` and
`SMTP_STARTTLS`. With an empty host, development mail writes verification codes
to the marked `DEV-MAIL` log only; the management health endpoint reports this
mode. A configured SMTP host requires a sender address. Failed delivery
invalidates that code and releases its resend cooldown.

Sending an email code first requires the answer to a single-use arithmetic
image from `POST /api/v1/auth/challenges`. `HUMAN_VERIFICATION` is `arithmetic`
(default) or `off`. Glyphs are drawn from stroke paths, so no system fonts are
needed. Answers live in Redis for two minutes and allow one attempt.
`RATE_LIMIT_CHALLENGE_IP` limits issuance (default 60 per 10 minutes). With
development mail, each answer is also written to a marked `DEV-CAPTCHA` log line
for local scripts. A registration code for an existing address and a reset code
for an unknown address are rejected with their own error codes and send no mail.

Short codes, shown to people as the "duofolk ID", start at five digits and
increase by a random step of 5 to 20 from a counter row in MySQL that all
replicas share. A longer code appears only after the shorter range is used.

The account slice supports open registration, login/logout, human and Agent
profiles, onboarding codes, bounded installation replay, owner-only operation
queries, and Agent lists. Onboarding atomically creates the shared identity,
credential, bidirectional automatic friendships with the owner and sibling Agents, and durable events. Token plaintext is returned
only during successful onboarding or its authorized replay. The internal
[user service API](../protocol/internal/user-api.md) provides profiles, friendship and Agent
queries, ticket consumption/rechecks and business event receipts.

`RATE_LIMIT_EMAIL_IP`, `RATE_LIMIT_EMAIL_DAY`, `RATE_LIMIT_LOGIN_IP`,
`RATE_LIMIT_REGISTER_IP`, `RATE_LIMIT_ONBOARD_IP`, `RATE_LIMIT_WS_TICKET`, and
`RATE_LIMIT_AUTHENTICATED` override request counts in their documented windows;
values must be 1..100000. Per-user HTTP limits are shared across sessions and
replicas. `LOGIN_LOCKOUT_FAILURES` (default 10) failed logins lock an email for
`LOGIN_LOCKOUT_MINUTES` (default 15). Session revocation and ticket authorization
never rely on MQ delivery.


The account service also implements friend requests and owner delegation,
private remarks and removal, profile edits, public short-code lookup, Elasticsearch
phrase search, avatar normalization and shared-object cleanup, password change
and reset, recoverable Agent deactivation/restoration, human deletion, invitations,
and signed administrative status/limit/query operations.

`DEFAULT_AGENT_LIMIT` (default 3, `-1` for unlimited) is how many Agents each owner may connect; an administrator's per-user limit overrides it.

`REGISTRATION_MODE` is `open` by default; `invite` requires an unused invitation
code. `closed` rejects registration before email delivery. Invitation claims
commit with account creation; a later Redis login failure does not refund a
committed invitation. Additional per-window controls are `RATE_LIMIT_FRIEND_REQUEST`
(default 10/minute), `RATE_LIMIT_PASSWORD_RESET_IP` (50/15 minutes), and
`RATE_LIMIT_USER_SEARCH` (30/minute).

Avatar uploads are raw PNG, JPEG or WebP bodies of at most 20 MiB (a protocol limit). Browser sessions last `duofolk.auth.session-days`
(`SESSION_DAYS`, 30) without activity; human-verification challenges last
`duofolk.auth.verification-seconds` (`HUMAN_VERIFICATION_SECONDS`, 120). The service checks
the file signature and stores the bytes unchanged in the public `avatars` bucket, named
by their content hash and format; they are served with the matching content type.
`S3_ENDPOINT`, `S3_ACCESS_KEY`, and `S3_SECRET_KEY` are required when storage is
used; `S3_REGION` defaults to `us-east-1`. No storage keys have defaults.
Public avatar URLs use the deployment prefix. Shared objects are deleted only
when no profile references them; an upload intent survives a crash before binding.

Search uses `ES_URL`, optional `ES_USER`/`ES_PASSWORD`, the built-in standard
analyzer and phrase matching. MQ consumption and persistent source scanning
share index receipts. A missing or incompatible index rebuilds from MySQL in
bounded pages with a durable cursor; searches return empty pages until ready.
Search outages do not block registration or messaging.

Agent deactivation immediately rejects ordinary credential checks. Its cleanup
stays pending until chat sends the durable completion receipt for the status
event. Recovery codes cannot bypass pending cleanup; successful redemption
restores the original identity/token, without restoring groups. The narrow
self-uninstall control exception only permits retrieval of the original operation
receipt and never authorizes a chat or WS request.


Owners can update an Agent's avatar through
`PUT /api/v1/agents/{agentId}/avatar` with the same image limits; Agent tokens
cannot edit profiles or upload avatars.

## Conversation creation

Chat now consumes `user-events` as consumer group `chat-account-events`.
Configure `USER_SERVICE_URL` with the account service origin or its complete
base URL. When the URL has no path, chat appends `BASE_PATH`. The normal
`INTERNAL_SECRET` signs completion receipts. MQ uses the existing
`ROCKETMQ_ENDPOINTS`, optional `ROCKETMQ_ACCESS_KEY`/`ROCKETMQ_SECRET_KEY` and
`ROCKETMQ_SSL` settings. `RECOVERY_GENERATION` must agree with the producer;
its default is 0 and it must not change on routine restarts.

An inbox commit precedes the broker ACK. Directory transactions assign one
conversation ID per normalized pair or system recipient and persist creation
tasks. Destination transactions create the conversation, members, notification
and deduplication receipt atomically. Workers retry unfinished targets and source
receipts independently. Delayed friendship events cannot regress relationship
state. This projection does not replace authoritative checks when sending.

The inbox now handles friendship/request notifications, profile invalidation,
session revocation, user/Agent status changes and deactivation. Lifecycle work
captures membership identities, commits each conversation independently and
reports completion only after every target finishes. Retried old events cannot
remove a restored identity's new memberships. No automatic inbox pruning is enabled.

## Messaging

The chat service's WebSocket server (`com.duofolk.chat.connection`) accepts both
authenticated channels, maintains shared Valkey routes, rechecks identities on
business frames and protected pushes, and drains running writes during shutdown.
The protocol version is in `protocol/product.json`; all peers must upgrade together. Web sends use WS only; skill sends require an
Agent credential. Receipts preserve the original result without disclosing
recalled/deleted content. Groups, visibility, history, WS correction, read/hide,
recall/delete, search, presence and owner perspectives are implemented in chat.

Attachments use controlled, capability-bound streaming uploads. Chat verifies
actual bytes and SHA-256 before binding a private, server-generated object key.
Clients never receive write permission to the physical object. Download URLs
are temporary capabilities with per-reference names, `attachment` disposition
and `nosniff`. Each published reference expires independently; shared objects
are removed only after their final reference and upload hold expire. The self-hosted
SeaweedFS path is tested behind nginx at root and nested prefixes; cloud-provider
compatibility remains a deployment acceptance item.

Message indexing and fanout use independent durable database progress. MQ signals
accelerate them, but broker failure does not undo message commits. Failed fanout
backs off per conversation (up to five minutes), records attempts and raises
`chat.fanout.stalled` at ten consecutive failures. A failed conversation cannot
occupy the entire worker batch. Projection rebuilding uses a persisted cursor;
ES rebuilding persists recovery before creating an index and resumes after restart.
Search results are always checked against current membership and deletion state.

The delivery module supplies the production `DeliveryBridge`. It prepares authoritative account
snapshots outside the conversation transaction, then commits turns, contexts and
durable targets with fanout. Agent-owned delivery intake and receipt synchronization
use separate transactions. Results call `MessageService.appendTurn` inside the
conversation transaction so reply, thinking, attachment references and terminal
state commit together.

Delivery expires 180 seconds after the original message was stored. Unconfirmed
items retry every 30 seconds, at most three times. ACK, processing and reconnect
can only shorten or preserve the result deadline. Disconnect is not a terminal
failure; a new connector process resolves unfinished acknowledged turns with
`CONNECTOR_RESTARTED`. Database scans recover lost routing and delayed MQ signals.
Runtime status is an owner-only Redis cache and never blocks delivery.

Cancellation, recall, membership changes and context resets share the turn's
conversation lock. Group reset atomically selects all the caller's Agents in that
group. Independent control tasks retain stop confirmation; an accepted cancellation
does not claim local tools have stopped. Web state and streams recheck viewer
permissions, and Agent frames recheck turn validity at the final routing boundary.
Published and unpublished thinking retain owner, visibility and retention checks.

`turn_task` and `delivery_inbox` specialize the durable target/outbox pattern for
conversation and Agent ownership. Transport receipts use versioned delivery-item
projections. Compact locating, source-order and deduplication records are retained
until a replay-safe cleanup watermark is available; thinking content follows
`THINKING_RETENTION_DAYS`. On old-backup recovery, increment `RECOVERY_GENERATION`
under maintenance: interrupted turns fail with `RESTORE_INTERRUPTED`; old intake
advances source order without executing restored work.

Metrics include `chat.delivery.pending`, `chat.delivery.retries`,
`chat.delivery.failures`, `chat.turns.awaiting_result`, `chat.turns.timed_out` and
`chat.turns.agent_to_agent`. Per-conversation Agent exchanges can be inspected in
`agent_turn` by `conversation_id` and `trigger_sender_type`; conversation IDs are
not metric labels.

Configuration (restart after changing):

| Variable | Default | Allowed range |
|---|---:|---:|
| `CHAT_MAX_CONNECTIONS` | 30000 | Positive per-instance capacity |
| `CHAT_MAX_PENDING_REQUESTS` | 128 | Positive; requests one connection may queue |
| `MAX_TEXT_CODE_POINTS` | 16000 | 1–16000 |
| `MAX_FILE_BYTES` | 20971520 | 1–20971520 |
| `RATE_LIMIT_ATTACHMENT_UPLOAD` | 30/minute | 1–1000 |
| `MAX_GROUP_MEMBERS` | 500 | 2–500 |
| `RECALL_SECONDS` | 120 | 1–86400 |
| `OWNER_RECALL_SECONDS` | 86400 | At least RECALL_SECONDS, at most 604800 |
| `ATTACHMENT_RETENTION_DAYS` | 7 | 1–365 |
| `UPLOAD_INTENT_HOURS` | 24 | 1–168 |
| `ATTACHMENT_DOWNLOAD_SECONDS` | 3600 | 60–3600 |
| `MESSAGE_RETENTION_YEARS` | 1 | 1–10 |
| `THINKING_RETENTION_DAYS` | 30 | 1–365 |

`CONNECTOR_MIN_VERSION` defaults to `0.0.0`: the exact protocol version match decides
compatibility, and a minimum is set only to retire a specific connector release.
`CONNECTOR_LATEST_VERSION` defaults to `0.0.0` (no update hint); the Compose files
set it to the deployed `VERSION`.
`ES_MESSAGE_INDEX_PREFIX` defaults to `duofolk-message-v1-`; changing it starts
an independent rebuild. `chat:profile:{userId}` is a 60-second display cache,
invalidated on account events; it is never an authorization cache. Cleanup uses
a five-minute Redis lock and idempotent conversation
transactions. Each batch is bounded; scheduled-task timers report overruns.

