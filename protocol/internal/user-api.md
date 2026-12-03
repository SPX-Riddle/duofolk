# User service internal API

The gateway, chat and admin services call these endpoints on the user service
base URL (including the instance prefix). Each caller keeps its own client and
request/response types. All operations require the normal signed internal
headers. The gateway never exposes `/internal/` routes.

| Operation | Endpoint | Result |
|---|---|---|
| Authenticate | `POST /internal/v1/auth/authenticate` | `AuthenticatedSubject` |
| Check friendships | `POST /internal/v1/friends/check` with `{pairs: [{userId, friendId}]}` (at most 500) | List of `{userId, friendId, friends, reason}` in request order; `reason` is `NOT_FRIENDS` when `friends=false` |
| List the friends of several users | `POST /internal/v1/friends/lists` with `{users: [{userId, after}]}` (1–100 users) | List of `{userId, friendIds, next}` in request order; see "Friend lists of several users" |
| Read friend remarks | `POST /internal/v1/friends/remarks` with `{pairs: [{userId, friendId}]}` (at most 500) | List of `{userId, friendId, remark}`, only for pairs where `userId` has `friendId` as a friend |
| Fetch profiles | `POST /internal/v1/profiles/batch` | List of `UserProfile`, at most 500 requested IDs |
| Fetch Agent states | `POST /internal/v1/agents/batch` with `{ids}` (at most 500) | List of `AgentSummary`; missing Agents are omitted |
| Consume a ticket | `POST /internal/v1/ws-tickets/consume` | `TicketAuthorization` |
| Recheck a connection's source authorization | `POST /internal/v1/ws-tickets/recheck` | Same `TicketAuthorization` after validation |
| Report a finished account cleanup | `POST /internal/v1/user-events/receipts` | Null success data; only for the cleanup events listed under "Durable events" |

Every read takes many objects at once; there is no read endpoint for a single ID. A caller sends the IDs one
operation needs in one request. The user service answers from its Valkey cache first and reads MySQL only for
what the cache misses, in one query, then fills the cache; a fill never overwrites a newer version.

Authentication requests use `kind=humanSession|agentToken` and `credential`.
Only the gateway sets `httpRequest=true` to charge the shared per-user HTTP
rate limit. `active=true` renews an existing human session. WS authorization
rechecks and ticket operations do not imply active use. Credential IDs in
responses are digests, never credentials usable by an external client.
`AuthenticatedSubject` carries `sessionGeneration` for human sessions, and the
gateway passes it on in its signed identity headers, so issuing a WS ticket
uses the request's authentication instead of authenticating again.

A consumed ticket is bound to channel, subject, source credential digest,
authorization version and (for humans) session generation. Chat must recheck
this authorization for business frames and new Agent deliveries; a signed
identity or a completed handshake is not a continuing authorization lease.
The recheck endpoint does not replace chat's current-connection, membership,
turn, context, or permission checks. A failed dependency must fail closed.

Missing profiles are omitted; unavailable storage is an error. Friendship
checks distinguish `friends=false, reason=NOT_FRIENDS` from dependency failure.
Each user's friends are cached under one key that also stores the relation
version; a read never queries MySQL first to learn the version. Every friend
mutation increments both users' relation versions in its owning transaction
and marks both cache entries as changing before it commits, so a delayed cache
fill cannot revive a deleted edge.

## Friend lists of several users

`POST /internal/v1/friends/lists` answers who to tell when several users change
at once, such as the presence notifications of one offline scan. The request is
`{users: [{userId, after}]}` with 1–100 distinct users; `after` is a decimal
friend ID or `"0"`. Each entry of the response is
`{userId, friendIds, next}`, in request order:

- `friendIds` are decimal IDs of the user's friends above `after`, ascending,
  at most 2000 (the friend limit) per user;
- `next` is the last ID returned when more friends remain, otherwise null. A
  caller asks again for only those users, with `after` set to `next`. Accepting
  a kept contact can take an account a little past the friend limit, so a
  second page is rare;
- a user that does not exist has an empty list and a null `next`.

The lists are one-way (who the user lists) and carry no remarks; read remarks
with `friends/remarks`. They come from each user's cached friend list: one
Valkey round trip for all users, one MySQL query for the users the cache
misses, and one round trip to fill them, at their relation versions.

## Durable events

The `user-events` NORMAL topic is created by the deployment initialization.
`UserRegistered`, `AgentCreated`, and `FriendAdded` append an `EventEnvelope`
and a durable `account-event` task targeting `chat` in the business transaction.
`FriendAdded.data` carries both IDs and their respective `userVersion` and
`friendVersion`. Versions are numeric in data; the common envelope's
`aggregateVersion` follows its string representation.

Redis session deletion is authoritative for logout. `SessionRevoked` contains
only the user ID, credential digest and session generation. It is persisted
after deletion; a crash or database outage between those steps can lose this
acceleration hint. Chat must reject the revoked session even if that event is
missing. No plaintext session or Agent token belongs in event payloads.

The publisher uses `ROCKETMQ_ENDPOINTS`, `ROCKETMQ_ACCESS_KEY`,
`ROCKETMQ_SECRET_KEY`, optional `ROCKETMQ_SSL`, and `RECOVERY_GENERATION` (0 by
default). Missing/unavailable MQ leaves tasks in MySQL for later delivery.
Do not change the recovery generation on routine restarts.

Message properties include `taskId`, `purpose`, `target`, and
`recoveryGeneration`. Chat validates ownership and generation, then commits
its deduplication record and local effects in one transaction and acknowledges
the broker message after the commit. A failure rolls back and leaves the
message unacknowledged, so RocketMQ redelivers it; the deduplication record
makes a redelivery take effect once. A task counts as delivered once the broker
accepted it; chat does not send a receipt for ordinary events.

The exception is an event whose cleanup spans many conversations
(`AgentStatusChanged` with status `deactivated`): chat works through it in
batches and POSTs `{taskId, eventId, recoveryGeneration}` to the receipt
endpoint as caller `chat` when the last batch is done. Until then the user
service keeps the cleanup pending and refuses to reconnect the Agent
(`AGENT_CLEANUP_PENDING`).

Agent deactivation/restoration and their persistent cleanup operations belong
to A19/A20. The current account slice does not fabricate completed cleanup,
rotate tokens, or create an independent skill credential.

## Account lifecycle and management

Only the signed `admin` caller may use the `/internal/v1/management/**`
endpoints described in [../http/README.md](../http/README.md) with the
`internal/management-*.schema.json` contracts.

Status operations retain durable operation receipts. Retry the same operation
with identical content; a conflicting retry is rejected. Human bans revoke
sessions and ban only currently active owned Agents with an owner-ban marker.
Unbanning restores only that marker; independently banned Agents remain banned.

For an Agent deactivation `AgentStatusChanged`, the `operationId` in event data
identifies its pending cleanup. Chat sends its account-event receipt
**only after** all required cancellation and group-exit targets durably complete.
The source then marks that operation complete, conditional on the Agent version;
a late receipt cannot change a restored Agent's state or new cleanup operation.
No account endpoint fabricates chat cleanup completion.

The `agentUninstall` authentication kind is internal and only used by the
gateway for `POST /api/v1/agents/self/uninstall`. It resolves the original token
even after deactivation so the control endpoint can return an existing receipt.
It must never be used for a WS handshake, ordinary business request or delivery.
The control endpoint itself validates operation content, age, ownership and
current state before creating any new mutation.

User search consumes `user-events` in its own `user-search` group. A durable
`user_search_receipt` is committed after indexing the current authoritative row;
source scanning repairs missed MQ messages. The source outbox currently has no
automatic pruning; any future retention job must require both chat completion
and search receipts (or a documented index rebuild watermark), preserving the
existing recovery generation requirements.
