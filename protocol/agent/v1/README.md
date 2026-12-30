# Agent WebSocket channel

The connector opens one `/ws/agent/v1` connection per hosted Agent, using a short-lived ticket obtained over HTTP. The ticket authenticates one Agent identity; the long-lived Agent token is never sent in a WebSocket frame.

## Handshake

`hello` and `welcome` are exchanged once per connection, including every reconnect. The connector sends `hello` within 10 seconds of opening the socket. It reports its protocol, connector and runtime versions, optional update/skill metadata, and `activeTurns`: every turn it has acknowledged and not yet seen `resultAck` for, including turns whose result is still waiting for acknowledgement. The server accepts only protocol `0.0.5` peers in this release; otherwise it sends `error` with `UPGRADE_REQUIRED` and closes with `4004`.

The server reconciles `activeTurns` before sending `welcome`:

- a sent turn that was never acknowledged is sent again;
- an acknowledged turn missing from `activeTurns` is failed with `CONNECTOR_RESTARTED`, because the connector lost it and it may have partly executed;
- a listed turn keeps running, with no time limit.

`welcome` carries the effective limits, the turn idle timeout, the run-mode ceiling and connector versions. Business frames start only after `welcome`. A new socket replaces the previous socket for the same Agent; a late `4002` on an old socket must not stop its replacement in the same process.

## Turns

A turn is either `chat` or `event`. A chat turn is one message for one Agent in one conversation. Event turns are identified by `turnType` and `turnId` without a conversation. Turn IDs may overlap across types; every acknowledgement, result, cancellation, reconnect reference, cache and deduplication key includes `turnType`.

1. The server sends `turn`. The prompt is rendered when the turn is sent, so attachment URLs are fresh.
2. The connector deduplicates by the complete locator `(turnType, conversationId when turnType is chat, turnId)`, replies `ack`, and hands chat turns to the native session selected by `contextKey`. It sends `prompt.message` as an ordinary user message, or `prompt.messageWithHistory` when present and the native session was just created; it adds no instructions of its own. From the `ack` on, the turn may have executed. The server resends an unacknowledged turn every 30 seconds while the connection is open.
3. The connector streams chat `turnEvent` frames on a best-effort basis. `streamType` is `text` (public reply text), `thinking`, or `tool` (a safe step summary without arguments, paths or output). `streamSeq` increases separately for `text` and for the process stream, where `thinking` and `tool` share one counter. A text event with `reset: true` replaces the current preview; otherwise text is append-only. The connector shows an unfinished line at once, holding it only while it may still become an `ATTACH:` or `NO_REPLY` control line, so control lines never appear. Reply text that precedes a tool call or a later assistant message is moved to `thinking` and cleared with a reset, so the preview ends as the reply. The connector batches events for 100 to 200 milliseconds.

`streamSeq` starts at `1` for each turn and each logical stream. The text stream and the process stream are independent; `thinking` and `tool` share the process counter. A reset replaces text without resetting its counter. The web protocol maps `text` to `reply` and both process event types to `thinking`, preserving the process counter while they interleave.
4. The connector sends exactly one `turnResult` with `outcome` `replied`, `noReply`, `failed` or `cancelled`. It keeps the result in memory and resends it with backoff (5, 15 and 30 seconds) and after reconnecting, until `resultAck`. The server deduplicates by the complete typed locator `(turnType, conversationId when turnType is chat, turnId)` and a digest of the result; a different result for the same turn is `IDEMPOTENCY_CONFLICT`. A result for a turn that already ended, for example after a user stop, is acknowledged without changing that outcome.

For `failed`, `error.message` is the native runtime's own error text, unchanged except for truncation to 16,000 code points; the connector writes its own text only for conditions it observes itself, such as the runtime process exiting. For a known runtime condition the connector may append one line of advice after a blank line, for example to check the OpenClaw Gateway. The server publishes that text as the Agent's reply message for the turn, like a `replied` result, but the message never starts another Agent's turn.

`turn.ownerLanguage` is the language of the Agent's owner. The connector writes every sentence of its own that reaches the chat in that language: attachment failures, the long-reply note and failure advice. When the field is absent it uses English.

There is no total execution limit and no queue limit. The connector fails a turn with `IDLE_TIMEOUT` when the native runtime produces no event for `welcome.limits.turnIdleTimeoutSeconds`, excluding the time between a tool's start and end. It fails a turn immediately when the runtime process exits or reports an error.

A turn that waits while its Agent is offline for `offlineGraceSeconds` (default 600, see `limits.json`) becomes `undelivered` and is never sent. The offline period is measured from the later of the turn's creation and the start of the disconnection.

## Cancellation

`cancelTurn` asks the connector to stop a turn for a sender request, recall, Agent removal or context reset. The connector calls the runtime's own stop for that turn and then sends `turnResult` with `outcome: cancelled`. That result is the stop confirmation. The web shows the turn as cancelled at once, but the next turn in the conversation waits for that result. When the runtime does not confirm the stop within a few seconds, the connector still sends `cancelled`, ignores the rest of that run's output and starts a new native session for the conversation's next turn. It does not end a runtime process, because the Agent's other conversations may share it.

## Liveness and reconciliation

The connector sends `ping` every 30 seconds with its current `activeTurns`; the server answers `pong`. Either side closes after 75 seconds without any frame. The server compares `activeTurns` with the turns it sent on that connection and fails an acknowledged turn that is no longer listed. Reconnect uses bounded exponential backoff with jitter, reset after one stable minute.

## Attachments

Input attachments carry signed download URLs. Output files are uploaded over HTTP with the Agent token: `POST /api/v1/attachments` with `turnId` (and `purpose: replyFullText` for the single long-reply file), then `PUT` to the returned URL. The attachment IDs go into `turnResult.reply.attachmentIds`. The welcome limits declare ordinary attachment count, full-text attachment count, single-file bytes and total attachment bytes. `maxTotalAttachmentBytes` is the derived ceiling for five ordinary files plus one full-text file at the per-file maximum; it is descriptive and does not add a separate cumulative-byte rejection rule.

## Close codes

| Code | Meaning |
|---:|---|
| 4000 | Protocol error |
| 4001 | Invalid or expired ticket |
| 4002 | Replaced connection |
| 4003 | Invalid session or deactivated Agent |
| 4004 | Upgrade required |
| 4005 | Banned account |
| 4008 | Rate limited |
| 4010 | Server stopping |
| 4011 | Receive buffer exceeded |

Unknown fields and message types are ignored for forward compatibility. If an unknown type includes an `id`, the receiver should return `error` with `UNSUPPORTED_TYPE`.
