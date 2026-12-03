# Administrator service

The service owns administrator accounts, Redis-only administrator sessions and
minimal operation records. It queries the user/chat services over signed internal
HTTP; it has no access to friendship lists, groups or chat history.

At first startup, `ADMIN_INITIAL_USERNAME` (default `admin`) and
`ADMIN_INITIAL_PASSWORD` (default `change-me-admin-password`) initialize one
super administrator. Log in and change that password immediately. Existing
accounts are never reset by changing initialization settings. Public endpoints
live under the configured base path followed by `/api/admin/v1`.

Sessions expire absolutely after 12 hours. The `asid` cookie is HttpOnly,
SameSite=Strict, scoped to `<BASE_PATH>/api/admin/`, and Secure for HTTPS.
Password, role and status changes coordinate database intents and Redis guards:
an interrupted change blocks authorization until recovery commits or aborts it.
Self password changes retain only the initiating session with its original
expiry. Role changes, disabling and external password resets revoke all sessions.

Account mutations and their records share one transaction. A shared account lock
serializes permission changes, including last-super-administrator checks and
bootstrap races. Password hashing is Argon2id with bounded concurrent work.
Recovery never persists plaintext passwords.

Management writes persist their ID, actor, action, target and request digest
before dispatch. Original results stay in the owning service's business receipts.
Pending receipt queries recover accepted work after a lost response. When
acceptance cannot be established, clients must resubmit their original request
and ID; see `protocol/http/README.md` for `retryRequired`.

`duofolk.admin.operation-retention-days` (`ADMIN_OPERATION_RETENTION_DAYS`) defaults to 365 and accepts 1–3650.
`duofolk.admin.session-hours` (`ADMIN_SESSION_HOURS`, default 12) is the absolute administrator session lifetime.
`ADMIN_LOGIN_LOCKOUT_FAILURES` (default 10) failed logins lock a username for `ADMIN_LOGIN_LOCKOUT_MINUTES`
(default 15), and `ADMIN_LOGIN_IP_LIMIT` (default 50) caps login attempts per client address in each 15-minute window.
Cleanup
deletes at most 1000 terminal records per table per run and never deletes pending
work. API code and records do not log passwords, tokens or warning text.

## Development verification

Run `./server/mvnw -f server/pom.xml -pl admin -am verify` with JDK 25 and Docker.

