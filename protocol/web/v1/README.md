# WebSocket channel

The browser opens one authenticated `/ws/web/v1` connection per tab. It obtains a short-lived ticket over HTTP, sends `hello`, and waits for `welcome` before sending business frames. A disconnected, reconnecting, or unauthenticated tab must keep its draft and must not fall back to an HTTP send endpoint.

`sendMessage`, `cancelTurn` and `markRead` are the chat write commands in this channel. `messageAccepted` and `messageRejected` use `replyTo` and echo `clientRequestId`; the receipt carries the message ID, its conversation `seq` and `sentAt`. The client keeps the same request ID and `requestCreatedAt` while verifying an uncertain send; it must not create a new request ID merely because an acknowledgement was lost.

## Inbox events

Every change a person must see arrives as an `inboxEvent`, numbered by that person's `inboxSeq`. Numbers increase by one per event across all conversations and all of the person's tabs. `welcome` and every `pong` carry the newest number.

| Event `inboxSeq` | Client action |
|---|---|
| local + 1 | apply it; local becomes this number |
| at most local | a repeated event, or a reused number after the server lost recent writes: either way, still merge `messageCreated`, `messageUpdated`, `turnUpdated` and `read` by their versions; drop other kinds |
| more than local + 1 | keep it, send `syncInbox {afterSeq: local}`, apply in order once the gap is filled |

`pong` with an `inboxSeq` above the local number, a reconnect, and a tab returning to the foreground also start `syncInbox`. `inboxSynced` returns at most 200 events with `hasMore`; it returns `resetRequired` when the requested range is no longer kept (more than 1000 events behind, older than the oldest kept event, or ahead of the server). After `resetRequired` the client reloads the conversation list and the open conversation over HTTP and continues from the returned `inboxSeq`. A page that opens fresh starts from `welcome.inboxSeq` and loads over HTTP; `hello.inboxSeq` is only sent by a page that reconnects.

Kinds:

- `messageCreated`, `messageUpdated`: `messageId` and the `message` as the receiver sees it (recalled messages carry no content). The sender's own `messageCreated` also carries `clientRequestId`, so the tab that sent it matches its local bubble without waiting for the receipt. A synchronized event omits `message` when the message is no longer visible to the receiver. Merge by message ID and `messageVersion`; place messages by their conversation `seq`, which may skip numbers and may arrive below a `seq` already shown. For a `messageCreated` from someone else above the local `readSeq`, the client adds one to the conversation's local `unread`, up to 100.
  The first `messageCreated` the receiver can see in a conversation (its `seq` is where the receiver's view starts, such as the notification of a new friendship) also carries the receiver's `conversation` summary as of that message. A client that does not list the conversation yet adds it from this summary without an HTTP request; without the summary it loads `GET /conversations/{id}` as before. Only the pushed event carries the summary; a synchronized event does not.
- `messageRemoved`: the receiver deleted `messageId` for themselves.
- `read`: the receiver's `readSeq` in this conversation, from any of their tabs, and the `unread` the server counted after it (at most 100).
- `hidden`: the receiver hid the conversation at `hiddenAtSeq`; it reappears when a later message arrives.
- `conversationUpdated`: the receiver's current `conversation` summary after a member, name, status or friendship change, or `null` when they are no longer a member.
- `turnUpdated`: a turn the receiver triggered changed `state`; its `stateVersion` never moves backwards.

Applying an event only updates local state; it never needs an HTTP reload. Events are idempotent by message ID and version and by turn `stateVersion`, so a repeated event is harmless.

## Turns

`turnStream` carries the live reply and thinking text of a turn to every tab of the person who sent the triggering message, whether or not they own the Agent. Other members only see the final reply; anyone who can see the reply can read its retained thinking with `turns/thinking`. Stream text is appended in `streamSeq` order per kind; the server sends `operation: append`. Lost stream text is not resent; the reply is authoritative.

`state` is `queued` (waiting on the server, including a sent turn not yet
acknowledged), `processing` (acknowledged by the connector) or a terminal state:
`replied`, `noReply`, `failed`, `cancelled`, `undelivered` (the Agent stayed offline
while the turn waited) or `skipped`. A stop request makes the turn `cancelled`
immediately. Turns do not carry the Agent's connection; clients read it from
`presence` frames and `presence/query`. A `processing` turn of a disconnected
Agent keeps running with no time limit until the Agent reconnects or the sender
stops it. System message content is a localized event type and parameters.

## Presence and errors

`presence` is a change of one friend's state; the client updates what it shows and does not query again.

Temporary authentication dependency failures use `error` with
`AUTH_SERVICE_UNAVAILABLE`; pause protected operations and retain the credential.
They must not be represented by `authExpired`.

`hello`, `welcome`, `ping`, and `pong` use the same UTC wire timestamp convention as the Agent channel. Unknown fields and types are ignored. `welcome.limits.webSyncIntervalSeconds` is no longer used: the client does not reconcile on a timer.
