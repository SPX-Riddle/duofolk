# Internal account events

The synchronous user service endpoints are described in [user-api.md](user-api.md).

`user-events` carries the existing `EventEnvelope` as JSON. Its version is
`schemaVersion`, independent of the public WS protocol version. The schema in
`user-event.schema.json` formalizes the envelope and the account events used
by conversation creation. Unknown event types must remain pending until their
business handler is implemented; receiving them is not permission to report
their business effects complete.

RocketMQ properties are `taskId`, `purpose=account-event`, `target=chat` and
`recoveryGeneration` (a nonnegative decimal string). Validate these before
persisting an event. `taskId` is 1–128 ASCII letters, digits, underscores or
hyphens. Event JSON is limited to 1 MiB in UTF-8. Routine restarts keep the generation unchanged. Events
from another recovery generation must not execute.

Chat handles one incoming event in one transaction: the deduplication record,
the conversation found or created by its unique key, members, relationship
versions and system messages commit together, and the broker message is
acknowledged after the commit. Cross-service data the transaction needs is read
in one batch before it starts. Completing one target must not suppress other
targets or independent events.

`FriendAdded` and `FriendRemoved` carry versions for both users. The versions
are global per-user relationship versions, not sequence numbers for the pair;
gaps are valid. Normalize the two IDs and their matching versions together.
A late event cannot regress the pair's state. A `FriendAdded` notification is
an independent historical action even when a newer removal has already arrived.
`FriendRemoved` is one-way: its `userId` (the remover) no longer lists `friendId`,
which ends the pair's mutual friendship. A newer removal also resets the
remover's view: their `visibleFromSeq` moves past the current history and the
conversation is hidden for them. Both members receive a `summary` conversation change.
The projected relationship (`relationship_active`) decides whether a direct
message or an Agent reply may be published; it may lag the account service by
the event delivery time (1–2 seconds). Account status still comes from the
per-user account record in Valkey, never from this projection.

Only for the cleanup of a deactivated Agent, which spans many conversations,
chat works in batches and, after the last batch, sends the signed
`POST /internal/v1/user-events/receipts` with
`{taskId,eventId,recoveryGeneration}`, retrying until the source returns success.
These cleanups must not be reported complete before cancellation and group exit
finish. No incoming payload or credentials are written to error logs.

Chat reads the remarks it shows in conversation names with signed
`POST /internal/v1/friends/remarks`; each remark is shown only to the user who
keeps it. Presence notifications read the friends of
every user they announce with one `POST /internal/v1/friends/lists`
(see [user-api.md](user-api.md)).

The signed `admin` caller may POST `/internal/v1/chat/warnings` with
`{operationId,userId,text}` (text 1–16000 code points). It receives
`{operationId,status}` with `status=pending|completed`; GET
`/internal/v1/chat/warnings/{operationId}` queries that same durable operation.
Identical retries preserve its original Agent/owner targets; conflicting
content is rejected. GET `/internal/v1/chat/agents/{agentId}` returns
`{agentId,online,model}`; model is reported by the connector.
The request/response schemas and examples are `chat-warning`, `chat-warning-status`
and `chat-agent-status`. These routes require a signed internal call from `admin`;
gateway user identities do not grant access.

`chat-fanout` FIFO signals contain `{conversationId}` and use that ID as the
message group. `chat-message-index` NORMAL signals contain `{conversationId,messageId}`.
Signals are accelerators only. Database cursors/tasks recover dropped signals;
neither a broker ACK nor delivery of a signal completes a business effect.

`POST /internal/v1/ws-tickets/activity` accepts the same bound
`TicketAuthorization` as recheck, revalidates it and renews a human session
only if its existing Redis lookup, session and generation still match.
Chat calls this for deliberate user actions such as sending/cancelling, never
for heartbeat, passive delivery, reconnect or periodic synchronization.

Human `UserStatusChanged` and `UserDeactivated` events include the new
`authorizationVersion` when available. Close only connections with an earlier
authorization version; the aggregate's account status version is a different
counter and must not be used to target newly issued sessions. Agent connections
continue to use their account status version.
