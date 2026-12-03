# HTTP protocol conventions

All paths are relative to the configured deployment base URL and use `/api/v1/`. The schemas in this directory describe a request, accepted credential kinds, and the allowed HTTP response statuses for the operation. Each schema declares `x-credentials` with one or more of `public`, `humanSession`, and `agentToken`. A successful or ordinary business rejection uses HTTP `200` with the common response body:

```json
{ "code": 200, "message": "ok", "data": {}, "traceId": "trace-1" }
```

HTTP `401` means that the human session or Agent credential is missing or invalid. HTTP `503` with `AUTH_SERVICE_UNAVAILABLE` means that the authentication dependency cannot currently be checked; clients keep their credential and retry according to the operation. Other business failures remain HTTP `200` with a registered numeric error code. A `413` response is reserved for an oversized request body at the HTTP boundary.

Endpoints marked `x-skill: true` accept the shared Agent token in `Authorization: Bearer …` (`dfa_<agentId>_<secret>`; the Agent ID lets the server find the Agent without a lookup by secret) and are part of the long-lived skill contract. They must remain additive within `/api/v1/`; an incompatible change requires `/api/v2/`. Browser session endpoints accept the normal human session cookie. A schema never permits the caller to choose a sender identity.

Each operation schema is a contract fixture containing `request` and `responses`;
the wire body is the request object or a response's `body`, not that outer
fixture. Request schemas include path/query parameters where applicable.
Success `data` is typed per operation; it is null only for commands with no
result. Examples include success, ordinary business rejection, and authentication
boundary failures. HTTP 401/503 examples also document gateway failures even
when a particular application endpoint is public.

Skill-documented operations also declare `x-http` (`method` and `path`, with named
path parameters matching the request schema). Documentation validation combines
path/query parameters with the JSON body before checking that request schema.
Binary upload metadata maps its headers through `x-http.headers`. These are
validation annotations and do not change wire requests.

`GET /api/v1/conversations/{conversationId}` uses `conversations/get` and returns
the same viewer-specific summary shape as the list. Membership is required; an
owner may use the existing `asAgent` perspective rules. Hidden conversations can
still be inspected directly, without unhiding them or marking them read. In a
summary's `lastMessage`, `kind` is `user` or `system` and `status` is `normal` or
`recalled`; clients localize from these fields instead of parsing the preview:
a recalled message carries an empty preview, and a system message carries its
event type key as the preview.

`GET /api/v1/agents/onboarding-operations/{operationId}` requires the original
owner's human session. It returns `pending`, `completed`, `expired`, or `revoked`;
only `completed` includes `agentId`. It never returns a token. Check the durable
completed outcome before applying code expiry. Issuing an onboarding code
returns `operationId`; exchanging it requires `installId`, `runtime`, and
`connector: { version, os, arch }`. Each issuance revokes the owner's previous
unspent codes, so only the most recently returned code can start a new exchange.
A valid replay with the original runtime returns the same Agent and credential.
A replay that requests a different runtime is rejected and must not change the
existing Agent or local installation. Runtime enforcement and transaction tests live in the user service.
`runtime` is not a fixed list: any identifier matching
`^[a-z][a-z0-9-]{0,31}$` is accepted, and the connector decides which
runtimes it supports. Clients show a known display name when they have one and
the identifier itself otherwise.

`clientRequestId` identifies one business operation within its documented scope. `requestCreatedAt` is the UTC creation time of that operation and stays unchanged on retries. The server checks authorization before consulting an idempotency receipt; an unknown request outside the verification window is rejected rather than executed as a new operation.

Human sessions expire after a configured period without active use (30 days by default). Authenticated HTTP writes
renew an existing session, except connection-ticket issuance and logout.
For reads caused by an explicit user action (including an explicit page refresh
followed by `/me`), the client may send `X-Duofolk-Activity: active`.
Background polling, automatic reconnect, passive reads and synchronization must
omit that header. This optional hint only renews an existing authorized session;
it never recreates missing Redis state or grants additional permissions.
WebSocket heartbeat and synchronization never renew a session.

Registration commits the account before issuing its Redis session. If that second
step fails, the response is `503/AUTH_SERVICE_UNAVAILABLE` without a new cookie;
the account remains registered and the user can log in after recovery.

Onboarding replay is available for 24 hours after successful redemption, only
for the original installation while the operation, owner and Agent remain
eligible. Code expiry does not erase a completed operation query. Issuance and
redemption both enforce the owner's current Agent limit; failure returns
`AGENT_LIMIT_REACHED` (20018). Connector version is connector metadata, not the
Agent runtime version. The deployment prefix is included exactly once in both
the onboarding instruction URL and the ticket handshake URL.

## Email verification codes and human verification

`POST /api/v1/auth/challenges` (`auth/challenges`) is public and issues a
single-use arithmetic challenge for an `action`; only `emailCode` is defined.
`image` is a base64 PNG showing an addition or subtraction whose result is a
non-negative integer. The question text and answer are never returned. The user
enters the result, and the client sends `captchaToken` as `challengeId.answer`
(decimal digits) with `POST /api/v1/auth/email-codes`. A challenge expires after
`expiresInSeconds` and allows one verification attempt, whether or not the answer
is correct. `data: null` means the deployment has disabled human verification;
the client then omits `captchaToken`. Challenge issuance is rate limited per
client IP.

`auth/email-codes` checks human verification before it inspects the email.
A missing, expired, reused, or incorrect answer returns
`HUMAN_VERIFICATION_FAILED` (20019); clients request a new challenge before
retrying. A `register` code for an existing account returns
`EMAIL_ALREADY_REGISTERED` (20003), and a `resetPassword` code for an address
without an account returns `EMAIL_NOT_REGISTERED` (20020). Neither case sends mail.
Human verification and rate limits are the protection against address probing.

## Account and relationship operations

| Schema | Method and path |
|---|---|
| `account/profile` | `PATCH /api/v1/me` |
| `account/password` | `POST /api/v1/me/password` |
| `auth/password-reset` | `POST /api/v1/auth/password-reset` |
| `users/get` | `GET /api/v1/users/{id}` |
| `friends/list` | `GET /api/v1/friends` |
| `friends/remark`, `friends/delete` | `PATCH`, `DELETE /api/v1/friends/{userId}` |
| `friend-requests/create`, `friend-requests/list` | `POST`, `GET /api/v1/friend-requests` |
| `friend-requests/get`, `friend-requests/withdraw` | `GET`, `DELETE /api/v1/friend-requests/{id}` |
| `friend-requests/accept`, `friend-requests/reject` | `POST /api/v1/friend-requests/{id}/accept`, `/reject` |
| `agents/friend-requests-*` | Owner-only `GET /api/v1/agents/{agentId}/friend-requests[/{id}]`, `POST .../{id}/accept`, `/reject` |

Friend list items contain a `user` profile and the caller's private `remark`.
Friend-request views never expose the sender's preset remark to the recipient.
Accepting may carry the recipient's optional `remark`, which becomes the remark of
their new contact; a recipient who already lists the sender keeps the existing remark.
A reciprocal request accepts the existing incoming request and returns its
accepted view. Cursors belong to their requesting identity and filter set;
changing identities or filters starts a new page sequence.

Removing a friend is one-way and does not notify the other user. The remover's
contact is deleted, their view of the private history is cleared and the
conversation leaves their list. The other user keeps the contact and the full
history. Private messages, reactions and group invitations require both users
to list each other, so the other user's later sends are rejected with
`NOT_FRIENDS` and never reach the remover. Either side may send a new friend
request; acceptance restores the missing row and keeps an existing private
remark. If the two become friends again, the remover sees the conversation from
the new friendship notification.

`PATCH /api/v1/agents/{agentId}` uses `agents/profile` and requires the owner's
human session. A profile may include its current `status`; this is informational
and never substitutes for authoritative credential checks.

`PUT /api/v1/me/avatar` accepts a raw PNG, JPEG or WebP body of at most 20 MiB.
`account/avatar` describes the content-type and byte-size metadata for this
binary request; its response is the updated profile. The service checks that the
bytes are a PNG, JPEG or WebP image and stores them unchanged; it does not resize or
re-encode them. `GET /files/avatars/{sha256}.{png|jpg|webp}` returns the stored bytes,
public and immutable, with the content type of their format.
The owner-managed `PUT /api/v1/agents/{agentId}/avatar` follows the same rules.
The larger upload allowance is additive; existing small uploads and stored images remain valid.

## Recoverable Agent deactivation

`POST /api/v1/agents/self/uninstall` and `DELETE /api/v1/agents/{agentId}`
require a stable client-generated `operationId` and UTC `requestCreatedAt`.
A new operation must be at most 24 hours old and at most 5 minutes in the future.
The same ID and timestamp return its original receipt, including after recovery;
conflicting content is rejected. Receipts are durably retained, with no automatic
time-based deletion in this implementation. A missing old receipt never starts
a new deactivation. The token control exception exists only at the self-uninstall
route, to authenticate the original Agent and retrieve this operation receipt;
it grants no ordinary business access to an inactive Agent.

`GET /api/v1/agents/{agentId}/operations/{operationId}` requires the owner.
`pending` means account access is revoked but chat cleanup has not reported its
durable completion. `completed` means the cleanup receipt was accepted. Only
then can the owner `POST /api/v1/agents/{agentId}/reconnect` for a recovery code.
Issuing a recovery code does not activate the Agent. The normal onboard exchange
restores the same ID and token after rechecking owner, state, cleanup and limit;
groups are not restored. `DELETE /api/v1/me` verifies the human password and
revokes all human sessions while deactivating owned Agents.

`GET /api/v1/users/search?q=...&cursor=...&limit=...` uses `users/search`.
A user ID is the only public identity of a human or an Agent, and the same
value identifies the account in every API, event and frame. It is a decimal
number without a leading zero, issued once and never changed or reused. IDs
start at five digits and are issued in increasing order with a random step of
5 to 20, so they grow past five digits only after the shorter range is used up.
A numeric query is checked exactly against user IDs first. Other matches use phrases in
the deployment's built-in Elasticsearch analyzer. Rebuilding the search index
returns an empty page; search failure does not affect messaging or login.

`PUT /api/v1/agents/{agentId}/avatar` uses the same binary rules and the
`agents/avatar` metadata schema; only the Agent's owner may upload it.

## Administrator accounts

`/api/admin/v1` uses only the `asid` cookie (credential kind `adminSession`).
Login is public. Cookies are HttpOnly, SameSite=Strict, scoped to
`<BASE_PATH>/api/admin/`, Secure on HTTPS, and expire absolutely after a configured period (12 hours by default).
The user `sid` and Agent Bearer credentials cannot authorize administrator routes.
An administrator with `mustChangePassword=true` may only read `/me`, log out,
or change their own password. Administrative account writes require `superAdmin`;
self-demotion and self-disable are rejected. Password changes retain only the
current session, with its original expiry; external resets revoke all sessions.
No password is stored in operation receipts or returned by account queries.
The `admin/*.schema.json` contracts declare the exact method and path.

Management writes use an `operationId` supplied by the client and preserved with
the original payload across retries. Warnings use a `warningId` scoped to the
target user; the server derives their operation ID and returns it. Use
`GET /api/admin/v1/operations/{operationId}` or the scoped warning-status route
to query progress. A successful HTTP exchange can report `pending`; only
`completed` confirms all downstream business effects covered by that receipt.
Permanent business failures keep their ordinary error code and are also recorded
as `failed` for operation queries.

`retryRequired=true` means the downstream acceptance could not be confirmed.
Keep and resubmit the original write with the original ID; do not create a new
ID. The server periodically queries receipts but does not persist warning text
or other request bodies in its administration log for blind replay. An accepted
warning with remaining targets reports `pending` and `retryRequired=false`.
Completed result data is read from the owning service; temporary unavailability
does not become an empty successful result.

User search accepts exact user IDs and email addresses; nickname
search uses a separate management index that includes banned/deactivated users.
User details paginate owned Agents with `agentsAfter` (up to 100 per page).
Both roles may read profiles and manage bans, warnings and invitations. Only
`superAdmin` may set a human user's Agent limit (`null` restores the instance
default, `-1` removes the limit).

Invitation results contain `batchId` and the original `codes`. Lists expose
`unused`, `used`, or `void`, including the batch note and use time/email.
Voiding a batch affects only unused codes; an explicit list containing a used
code fails atomically. Cursor values are opaque and bound to their filters.

Internal management calls require the signed `admin` caller:
`GET /internal/v1/management/users`, `GET /users/{id}`, `GET /invites`,
`POST /operations`, and `GET /operations/{id}?action=...` under that prefix.
The corresponding `internal/management-*.schema.json` contracts use the same
profile/result shapes. The operation command adds `action` and uses `userId`
instead of the public path ID. Writes never retry automatically at the transport
layer. The receipt GET returns the original downstream result or `NOT_FOUND`.

Owner-managed friendships use `GET /api/v1/agents/{agentId}/friends`,
`PATCH /api/v1/agents/{agentId}/friends/{userId}` and
`DELETE /api/v1/agents/{agentId}/friends/{userId}`. They accept only the active
owner's human session and use the Agent's friendship/remark perspective. They
never return or require the Agent token. The existing pagination and friendship
mutation rules apply; these additive endpoints are not skill capabilities.

`GET /api/v1/conversations/direct/{peerId}` resolves an existing private conversation, including a hidden one. It accepts the owner-only `asAgent` perspective, returns the same summary as `conversations/get`, and never creates, unhides, or marks a conversation read. Missing membership returns `NOT_FOUND`.

Friend-request lists accept additive `box=all&status=all` filters to return incoming
and outgoing history together, in descending creation-ID order. Default filters
remain incoming/pending. Cursors remain bound to the viewer and both filters;
processing a request never changes its position in the history.

`GET /conversations/{id}/mentions?afterSeq=&limit=` lists, oldest first, the viewer's
unread mentions after `afterSeq`: normal user messages from other members that mention the
viewer, or mention everyone when a human sent them. Recalled, viewer-deleted, expired and
pre-join messages are excluded; `hasMore` pages by the last returned `seq`. Conversation
summaries may include `hasUnreadMention`, a write-time marker that can briefly stay true
after the mentioning message is recalled; the endpoint is authoritative.

Human message reactions use the idempotent `PUT /conversations/{id}/messages/{id}/reaction`
desired-state operation. Forwarded records use the authorized paged
`GET /conversations/{id}/messages/{id}/record` read endpoint. Quoting and forwarding
remain on `sendMessage` over WebSocket. See [message actions](../flows/message-actions.md)
for membership, snapshots, attachment expiry and receipt semantics.

The authenticated `/api/v1/me` projection includes the human's read-only email.
Email is not included in public profiles, batch lookups, Agent profiles or
conversation membership records.

Owner-only Agent runtime responses optionally include `lastOnlineAt`, the last
authenticated connection observation retained across disconnects. Updates are
throttled to 15 seconds. A missing observation is null and must not be displayed
as a fabricated time or interpreted as a live connection.
