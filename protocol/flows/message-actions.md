# Message actions

These are additive v1 capabilities. Existing `replyTo` remains the reserved null
field; quoted replies use the optional `content.quoteMessageIds` (or the original single
`content.quoteMessageId`) on `sendMessage` and the optional `quotes` and `quote`
projections on messages. Old clients can still render the
message body. No HTTP human-message sending fallback is introduced.

## Quotes

A message may quote one to five normal user messages in the same conversation, in
the order the sender chose. Senders use `quoteMessageIds`; the original single
`quoteMessageId` remains accepted as a one-item list, and a request cannot carry both. Sending
requires the sender to be able to read that source, including membership,
join boundary, retention and per-user deletion. The reference participates in the
send request digest and receipt. Retrying a committed send does not create another
message, even if the source is subsequently unavailable.

Each read resolves the source for that viewer. An available quote contains
`messageId`, `available: true`, `seq`, `senderId` and at most 240 code points of
plain text. No private thinking, download capability or nested quote is included.
A recalled, deleted, expired or otherwise inaccessible source produces only
`messageId` and `available: false`. Clients must replace previously cached quote
previews on synchronization. Recalling the quoting message removes its quote.

Message projections list every quote in `quotes` and repeat the first one in `quote`,
so clients that only know the single-quote field still render a preview.

## Reactions

`PUT /api/v1/conversations/{conversationId}/messages/{messageId}/reaction`
accepts `{emoji, active}` from a human session. It sets the caller's desired state;
it is not a toggle, so retrying the same request is idempotent. Supported emoji
are the 48 values enumerated in the contract, listed in display order; clients
show them as one picker. Agent perspectives cannot mutate reactions.

The server checks active identity, writable conversation, current direct friendship,
membership, join boundary, retention, deletion and normal user-message status.
Each user has at most one membership for each supported emoji on a message.
The message projection includes `emoji`, `count`, `mine` and `userIds` for each
nonempty group. IDs refer to participants, not private profile attributes.
Mutation increments `messageVersion` and sends `messageUpdated`; normal sync
recovers missed updates. Recalled messages expose no reactions.

## Forwarding

Human `sendMessage.content` may include `forward: {conversationId, messageIds,
mode}`. `individual` requires one source; `merged` accepts 1–50 sources.
Sources must be normal user messages readable by the sender at submission.
System messages, nested forwarded records and inaccessible sources are rejected.
Mentions, quotes, thinking and model metadata are never copied. Explicitly
forwarded snapshots become content of the destination conversation; its members
need destination access, not membership of the original conversation. Source
deletion/recall does not retroactively recall an already shared snapshot.

No new human HTTP send route is added. Each destination/message uses a separate
normal send receipt, retaining the same client request ID and timestamp for
verification and retries. A recipient batch may partially succeed. The client
retains receipts per item and retries only unsettled items with their original
payload. New attachment uploads and mentions cannot accompany a forward.
Optional `text` is a sender's note, prepended to an individual snapshot or displayed
above a merged record. Forwarded text must fit the existing message text limit.

The server creates a sanitized snapshot and destination attachment references in
the same transaction as the send receipt. References preserve original file
expiry; forwarding never extends storage lifetime or exposes private thinking.
Expired/unavailable files reject the send. A source with more than five files
cannot be forwarded individually. Shared objects remain pinned while any
unexpired destination reference exists.
The existing limit of five files also applies to the complete merged message;
over-limit forwards are rejected atomically.

Merged messages have `content.record: {count, preview}`. Authorized readers fetch
20 entries at a time from `GET /conversations/{id}/messages/{messageId}/record`.
The index cursor is local to that immutable record. Each entry includes index,
availability, sender name, timestamp, text and authorized attachment references.
Only destination members (or their authorized Agent owner perspective) may read.
Recalled/deleted/expired destination messages cannot expose the record.
