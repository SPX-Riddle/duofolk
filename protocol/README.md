# duofolk protocol

Version `0.0.5` is the current pre-release protocol for the `/ws/agent/v1` and `/ws/web/v1` channels. Peers must use exactly the same protocol version. Before the first public release, each incompatible change increments the last component; additive changes keep the version. The first public release will use `1.0.0`. The protocol version is independent of the product release version that connector, server and web share.

Every frame is one UTF-8 JSON object. IDs and sequence numbers are decimal strings; machine timestamps are UTC `yyyy-MM-dd HH:mm:ss` with no `T`, `Z`, milliseconds, or offset. Unknown fields and message types are ignored by receivers; the validator is stricter for checked examples so spelling mistakes are caught.

A conversation `seq` is unique and increasing within its conversation, but it may skip numbers, and a message with a lower `seq` may become visible shortly after one with a higher `seq`. Use it to order messages and to bound ranges (`beforeSeq`, `afterSeq`, `readSeq`), never to count messages or to decide that everything up to a number has arrived. A web client detects missed changes only by its `inboxSeq`, which has no gaps.

WebSocket close codes: `4000` protocol error, `4001` invalid ticket, `4002` replaced connection, `4003` invalid session or deactivated agent, `4004` upgrade required, `4005` banned, `4008` rate limited, `4010` server stopping, `4011` receive buffer exceeded.

`errors.json` is the shared numeric error registry, including the structured fields each error may return. `limits.json` defines defaults and hard ceilings; a server may lower effective limits but clients cannot raise them. `examples/common/` contains reusable public values, while `examples/flow/` contains the normalized payloads from the end-to-end message flow; both are validated against the same schemas.

## Change log

- `0.0.5` (2026-12-23): Agent turns identify `chat` or `event` explicitly;
  event turns have no conversation or message history, turn references are
  scoped by type, runtime and stream fields use explicit names, and text streams
  may reset their preview.
- `0.0.4`, added 2026-11-26 without a version change: a direct conversation's
  `peer` carries `status` when the peer is banned or deactivated, and a
  deactivated peer makes the conversation `readOnly`. Sending to it fails with
  `USER_DEACTIVATED`, as the architecture already required. Receivers that
  ignore the field still get the error on send.
- `0.0.4` (2026-11-26): `turn.prompt` no longer has `instructions`. The rules
  travel inside `prompt.message`, which the connector passes to the runtime as
  an ordinary message. Direct conversations may add `prompt.messageWithHistory`,
  used for the first input of a newly created native session. The web channel
  is unchanged apart from the version.
- `0.0.3` (2026-11-23): a conversation `seq` may skip numbers and may appear
  out of order for a moment (see above). `unread` in a conversation summary is
  counted by the server, at most 100, and the `read` event carries the new
  `unread`. The Agent channel frames are unchanged apart from the version.
- `0.0.2`, added 2026-11-22 without a version change: the first `messageCreated`
  a person can see in a conversation may carry their `conversation` summary, so
  the client lists a new conversation without loading it. Receivers that ignore
  the field load the summary as before.
- `0.0.2` (2026-11-20): the web channel delivers every change as a numbered
  `inboxEvent` and recovers gaps with `syncInbox`/`inboxSynced`; `welcome` and
  `pong` carry the newest `inboxSeq`. Removed: the push frames `messageCreated`,
  `messageUpdated`, `conversationChanged`, `turnUpdated` and `notification`, the
  per-conversation `syncConversation`/`conversationSynced` and
  `syncConversationList`/`conversationListSynced`, every `viewVersion`, and
  `POST /api/v1/conversations/{id}/read` (replaced by `markRead`/`readMarked`).
  `messageAccepted` keeps only `clientRequestId` and the receipt. Live thinking
  goes to the trigger sender and retained thinking to anyone who can see the
  reply. Agent tokens are `dfa_<agentId>_<secret>`. The Agent channel frames
  are unchanged apart from the version.
- `0.0.1` (2026-11-13): first finalized pre-release baseline. It replaces the
  draft versions `0.1` through `0.6`. WebSocket messages are unchanged from
  draft `0.6`, so draft peers receive `UPGRADE_REQUIRED` and must update. The
  user ID is now the only public account identity: profiles no longer carry a
  separate `shortCode`, and `GET /api/v1/users/by-code/{code}` is removed.
  An Agent reply's `turn.hasThinking` tells the Agent owner that retained
  thinking can be read with `turns/thinking`; other viewers never receive it.
  Turn states no longer carry `connectionState`; whether an Agent is connected
  comes only from presence.

## Validation

This directory only describes the protocol. Server, web and connector keep their
own hand-written constants, types and test fixtures and never read these files at
build or run time. A protocol change is made here first and then applied to each
component in the same change.

Run `pnpm -C protocol validate` from the repository root. The command compiles all
schemas, checks every example and boundary fixture against them, runs the
validator regression tests and checks the error registry for duplicate names,
codes outside their owner range and drift from `common/error-code.schema.json`.
Vendor-specific examples are outside this protocol.

The wire schemas allow unknown fields. A separate strict example validator uses
`unevaluatedProperties` to catch typos through relative references and conditional
branches without changing receiver compatibility. Validators must register the
`utc-timestamp` format from `tools/validation.mjs`; it validates calendar dates
only on timestamp fields. Arbitrary message text is never parsed as a timestamp.
Frame size is checked after JSON serialization in UTF-8, including escaping.
`x-maxUtf8Bytes` bounds thinking text by encoded bytes; it is also registered by
the validator and is independent of the whole-frame limit.

The account surface includes friend requests and owner
management, friend lists/remarks/removal, profile/avatar edits, password reset
and change, public profile/user-ID search, and recoverable Agent lifecycle.
Their implementation and integration acceptance are tracked in the account
module rather than implied by schema validation.
