# common

Shared library for every server service. It is a plain jar; services add it as a Maven dependency. Packages:

| Package | Contents |
|---|---|
| `com.duofolk.common.core` | Error codes, API response envelope, deployment settings, JSON defaults, scheduling |
| `com.duofolk.common.web` | Request context, signed internal calls (`InternalServiceClients`, timeouts in `duofolk.internal-http.*`), identity resolution, `ApiResponses`, and `CommonExceptionHandler` for every servlet service |
| `com.duofolk.common.data` | Snowflake IDs, worker leases (`worker_lease` mapper), MyBatis defaults |
| `com.duofolk.common.redis` | Redis client settings, Lua scripts, failure translation, rate limits, login lockout, locks, credential digests |
| `com.duofolk.common.search` | Elasticsearch failure translation, versioned writes, index creation, `search_after` paging |
| `com.duofolk.common.mq` | Reliable tasks (`outbox_event`, `business_task`, `consumed_event` mappers) and RocketMQ clients (`RocketMqClients`: topics, consumer groups and timeouts from `duofolk.rocketmq.*`) |
| `com.duofolk.common.storage` | The S3 client setup shared by avatars and attachments (`duofolk.s3.*`, including timeouts) |
| `com.duofolk.common.observability` | Logging, metrics and tracing |

MySQL, MyBatis, RocketMQ, Spring Data Redis and Elasticsearch are optional dependencies: a service declares the starters it uses, and common's beans for a middleware appear only when its client is present, so the gateway carries no database, broker, cache or search client. Common also keeps Redis and Elasticsearch out of every service's health (`MiddlewareHealthDefaults`): their outages fail only the features that use them. Test helpers (`com.duofolk.common.test`) ship in the `common` test-jar.

## IDs and worker leases

This module owns Snowflake ID generation and worker lease safety. User leases use worker IDs 0–127, admin 128–191, and chat 512–1023. A lease is 60 seconds, renewed every 10 seconds, and ID issuance must stop when renewal health is uncertain. `DatabaseWorkerLeaseStore` allocates and renews leases under the `worker_lease` row lock.

Common's mapper XML lives in `src/main/resources/mapper/common/` and is loaded by the services' `mybatis-plus.mapper-locations` (`classpath*:mapper/**/*.xml`). Its mapper interfaces are bound through the XML namespace and read from the `SqlSessionTemplate`, so they do not change the services' mapper scanning. Tests without a Spring context build them with `TestMybatis`.

## Reliable tasks

`ReliableTasks` is the durable implementation; the MQ auto-configuration provides it whenever MyBatis
is present. It uses the same data source and transaction manager as the owning business repository. `append` and `enumerate`
reject calls outside a business transaction. Apply the service's versioned
outbox/task/ledger migrations first.

Create events in the business transaction, enumerate each target page in a short
transaction, and persist its continuation cursor. Only set enumeration complete
after the business-specific convergence scan. Schedule `ReliableTaskDispatcher`
on a dedicated monitored scheduler. It claims a bounded batch, commits the claim,
and calls RocketMQ outside the transaction. Claims expire after a process dies;
claim tokens fence stale senders. Broker ACKs reschedule the receipt check, rather
than completing or deleting the task. Retries have capped backoff and no expiry.

The destination calls `consume(purpose, eventId, target, effect)` using its own
transaction manager. The unique ledger insert and effect commit together. A
duplicate means that the original effect committed; resend the same receipt.
The source records that receipt with `receipt(taskId)` in its local transaction.
Different purposes and targets never share a global event-only deduplication key.
Projection handlers use conditional aggregate-version updates; action handlers
deduplicate independently and must not drop an older action because a newer
projection arrived first.

`RocketMqSender` also exposes FIFO (message group) and delayed delivery on their
own typed topics. `traceparent` is a message property. Durable task consumers
must validate target ownership and recovery generation before applying effects.

### Recovery and retention matrix

| Event/task family | Source of truth | Target and completion | Replay and cleanup boundary |
|---|---|---|---|
| Account/friend/Agent lifecycle | Account transaction and outbox | Each affected conversation or projection; durable receipt per target | Retain incomplete enumeration and targets indefinitely; converge against authoritative account state before completion |
| Conversation append/delivery creation | Conversation message/turn transaction | Each Agent delivery owner | Receipt only after destination transaction commits; replay outstanding tasks after broker loss |
| Receipt synchronization/cancel/reset | Agent or conversation owner and current turn/context | Each relevant owner/connection projection | Fence old context/connection/generation; retain control and dedup until result/recovery window closes |
| Search and user conversation directory | Messages, memberships, authoritative versions | Each index/document or user directory row | Rebuildable; version-conditional writes plus resumable rebuild cursor |
| Attachment cleanup | Upload/object/reference facts | Physical object and reference state | Recheck active references before deletion; retain unfinished compensation |
| Admin operation | `admin_operation` and owning service facts | Per-operation local or remote effect receipt | Never put plaintext credentials in events; unknown outcomes remain pending for receipt reconciliation |
| Ephemeral stream/online hints | Current live connection and persisted final state | Best effort | No durable recovery of temporary fragments; final state remains authoritative |

Business modules implement these handlers and select replay windows; the shared
library does not invent their state machines or a universal seven-day retention.
`cleanCompletedBefore` requires a caller-supplied safe watermark and current
generation, completed enumeration, and **all** target completion times below the
watermark. Destination ledgers are deliberately not deleted by producer cleanup.
Their owner must retain them across every producer replay window and restoration
margin. Old-backup recovery increments the generation only after reconciling
business state; it does not revive old executable tasks.

On broker loss, restart the scanner from MySQL. After a crash between send and
mark, wait for claim expiry. After a lost destination ACK, resend and return the
existing receipt. For a partially completed multi-target event, resume unfinished
targets and the stored enumeration cursor. Never delete pending rows to clear an
alert. Metrics expose pending tasks, sends and retries.

## Redis

Services use Spring Boot's Redis auto-configuration (`spring-boot-starter-data-redis`, settings under `spring.data.redis.*`, `REDIS_URL` in the environment) and share one Lettuce connection. `RedisConfiguration` makes commands fail at once while Redis is disconnected, so callers report Redis as unavailable instead of waiting. Setting `spring.data.redis.cluster.nodes` switches to Redis Cluster, so a multi-key script must keep all its keys in one hash slot.

Keys use `<service>:<purpose>:<id>`; conversation-scoped keys use a hash tag such as `chat:{4201}:summary`. `RedisConfiguration` provides these beans; a service replaces one by declaring its own:

- `ScriptedRedis` runs Lua scripts by SHA through `StringRedisTemplate`, and `execute` reports any Redis failure as "temporarily unavailable". user and admin declare their own instance so that failures use `AUTH_SERVICE_UNAVAILABLE`.
- `RedisRateLimitStore` backs fixed-window limits (`FixedWindowRateLimiter`), which fall back to per-replica counters when Redis is unavailable.
- `RedisLockStore`, `DistributedLock` and `LockedTask` provide locks that release and renew only when the stored token matches.

`LoginLockout` locks a login subject after repeated failures; user and admin create it with their own key namespace. `CredentialDigest` hashes credentials before they appear in keys. Services keep their own keys and Lua scripts. Tests without a Spring context connect with `com.duofolk.common.test.TestRedis`.

## Elasticsearch

Services use Spring Boot's Elasticsearch client (`spring-boot-starter-elasticsearch`, settings under `spring.elasticsearch.*`). `SearchIndexes` wraps it with what every search index needs: any failure becomes `UNAVAILABLE` "Search is temporarily unavailable", writes and deletes use external versions so an older event never overwrites a newer document, index creation accepts an index created at the same time by another replica, and `after`/`sortValues` implement `search_after` paging. Services keep their own mappings and queries. Tests build a client with `com.duofolk.common.test.TestElasticsearch`.
