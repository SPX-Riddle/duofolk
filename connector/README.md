# duofolk connector

The Go connector hosts local agents and connects them to one configured duofolk instance. It preserves deployment URL prefixes and keeps each agent's credential, session mapping and attachment cache separate.

## Build and verify

Go 1.26 or newer is required. Protocol constants and wire types in `internal/protocol` are maintained by hand from the specification in `../protocol/`.

```sh
go mod download all
go run ./tools/licenses
go test -race ./...
go test -race -tags duofolk_fake ./...
go vet ./...
go run honnef.co/go/tools/cmd/staticcheck@v0.6.1 ./...
go build -o bin/duofolk ./cmd/duofolk
```

Production builds reject the fake driver. Tests that exercise the fake driver and local fake server require `-tags duofolk_fake`. Live runtime tests and OS service tests are opt-in; synthetic fixtures are not evidence of real runtime compatibility.

## Local configuration

`DUOFOLK_HOME` or `--home` selects the data directory. The default is `~/.duofolk`, or `%LOCALAPPDATA%\duofolk` on Windows. One directory belongs to one instance.

```toml
# config.toml
base_url = "https://example.org/nested/chat"
install_id = "a-unique-local-installation-id"
auto_update = true
```

Each connected Agent has `agents/<id>/agent.toml` and `agents/<id>/context.env`:

```toml
# agents/1842/agent.toml
id = "1842"
runtime = "codex"
runtime_dir = "/opt/homebrew/bin"            # where connect found the CLI in the Agent's own PATH
skill_dir = "/Users/alice/.codex/skills/duofolk"
workdir = "/Users/alice/projects/demo"
```

`context.env` holds the instance URL, Agent ID and Agent token (mode 0600); it is the only local copy of the credential. Platform profile data such as nicknames is not stored locally.

The service appends `runtime_dir` to its own PATH before starting an Agent and resolves the CLI by its command names, so runtime upgrades and moves are picked up. `connect` installs the signed platform skill into the runtime's user-level skill directory (for example `~/.codex/skills`, honoring `CODEX_HOME`). Updates replace it there; removing the last local Agent of a runtime removes it.

The supported runtimes, their command names and skill directories are listed in `internal/catalog`. A runtime of any version is used; its version is reported when `--version` prints one, and a version that cannot be read does not block it; `duofolk connect --help` prints the runtime values. How each ACP runtime is driven (launch arguments, run-mode mapping, login and extension requests) is in the profile table `internal/driver/native/acp_profiles.go`.

`connect --base-url` can initialize this configuration. Repeat the same onboarding command after a recoverable error. Local runtime checks happen before the onboarding code is exchanged.

```sh
duofolk connect --base-url https://example.org/nested/chat --code dfc_example --runtime codex
duofolk status --json
duofolk agent list
duofolk doctor
duofolk logs <agent-id> -f
```

The release manifest and skill archive must be signed by an embedded trusted key. An ordinary development build trusts no release keys; it cannot silently bypass verification. Use a development key only for an isolated development instance.

```sh
go run ./tools/devkey
```

Read `.devkey/public.json` into the `internal/buildinfo.PublicKeys` linker variable when building a development connector, and use the matching private key to sign the development manifest. Never publish the private key or use a development key in a production build.

## Runtime behavior

The server queues turns and sends one turn at a time per conversation, so the connector has no local queue and no concurrency limit: it acknowledges and runs every turn it receives, in parallel across conversations. There is no total execution limit; a turn fails only when the runtime exits, reports an error, or produces no event for the server's idle timeout (default ten minutes, paused while a tool runs). Results stay in memory until the server acknowledges them, are retried with backoff and resent unchanged after a reconnect, and `hello`/`ping` report the turns still in progress. Process restarts do not restore turns; the server then fails them as `CONNECTOR_RESTARTED`. A cancellation interrupts the runtime, ends the driver if the interrupt is not confirmed within a few seconds, and is confirmed by a `cancelled` result.

The connector injects no instructions of its own. Every turn message carries the platform rules, so each runtime receives it as an ordinary user message: no developer instructions, no appended system prompt, no prefix. A rules update in the template takes effect with the next message and never forces a new native session. Original native history files are never deleted by the connector.

On a successful Codex turn, the connector saves the native turn ID with the thread mapping. If another writer holds the thread or its history has advanced, the connector requests a fork through that completed turn and verifies the returned boundary. Without a verifiable checkpoint (including older nonempty mappings) or compatible fork support, it opens a blank thread. The original thread is never deleted.

Kimi, DSH and Vibe get two short waits for a conflicting writer during restore before starting fresh. Kimi can also reject a prompt before launch. A stale handle is closed and restored with its permission mode, and a persistent conflict falls back to a new session. Kimi restores the entire shared history, including edits made in another client. Use read-only views to inspect a conversation without adding messages. A timeout or a lost response never authorizes resubmitting a task.

When a direct turn carries `prompt.messageWithHistory`, the driver sends it instead of `prompt.message` as the first input of a native session it has just created (a session the runtime could not restore, or one discarded after an unconfirmed stop), so the conversation continues with its recent messages. A restored session receives `prompt.message`. For pi the connector verifies RPC readiness and the returned session ID before atomically saving the mapping; startup or persistence failures preserve the previous mapping for retry.

Claude uses a private plugin wrapper for its verified skill and interrupts unattended permission requests. Its own automatic memory stays on; Claude Code keeps it per working directory, so all of the Agent's conversations share it. Each ACP runtime's run modes map explicitly to session modes, session settings or launch arguments; a run mode without a mapping fails with `UNSUPPORTED_RUNTIME`. A mapped value the runtime no longer offers fails a restricted session instead of falling back to the runtime's default; a full session, which a default cannot widen, skips it and reports the reason in the runtime status. OpenCode receives a process-local permission override and selects its session mode setting. OpenClaw requires its Gateway and uses a dedicated Gateway session for the configured working directory and permission mode; when the Gateway cannot apply that policy a restricted session fails, while a full session continues with the runtime defaults and reports it; it still runs as the user's main OpenClaw agent, with that agent's identity and memory. DSH runs a private process per run mode with an explicit startup sandbox patch and isolated skill roots. No global DSH profile is modified. Runtime compatibility is version-sensitive; check the verification records before treating an agent/OS combination as supported.

Stopping a turn uses the runtime's own stop for that turn and affects no other conversation, even though Codex and the ACP runtimes run all of an Agent's conversations in one process. Codex leaves an interrupted turn's commands running as background terminals, so the connector terminates the ones that turn started. Claude is interrupted through its own control request and pi through its abort command, which end their shells; killing their processes instead would leave those shells running. When a runtime does not confirm the stop within a few seconds, the connector still reports the turn as cancelled, ignores the rest of its output and starts a new native session for that conversation's next turn; it closes a process only when the process holds that conversation alone (Claude, pi). Work that a runtime keeps running after a stop is a limitation of that runtime; the connector does not clean it up. Some models give Codex message items their phase only when they complete; such messages are classified then, so their reply text is not streamed.

## Services and maintenance

```sh
duofolk service install
duofolk service start
duofolk service run       # foreground; useful without an OS supervisor
duofolk service stop
duofolk update --check
duofolk update
duofolk verify-install
duofolk agent remove <agent-id>
duofolk uninstall
```

Services use launchd on macOS, systemd on Linux, and Task Scheduler on Windows. Linux user services need linger to survive logout. Installation captures the environment needed to locate runtimes. Local control uses a private Unix socket or a current-user-only Windows named pipe.

Disruptive commands invoked by an agent are scheduled, allowing the current reply to be acknowledged first, with a two-minute maximum wait. Updates are executed by an independent OS job running a temporary `duofolk-maintenance` copy of the connector. The helper rechecks the manifest signature and candidate hash, replaces the binary, and rolls back if the previously online agents do not reconnect within five minutes. When it finishes, it deletes its job directory and unregisters its OS job. Only one such job runs at a time: before starting one, the connector removes the leftovers of jobs that failed to start or crashed, ignores a repeated update request while an update runs, and rejects other actions until it ends. On macOS each update shows two background-activity notices, one for the helper and one for the replaced binary, because the release binary is not signed with an Apple Developer ID.

`agent remove` and `uninstall` request platform deactivation with a stable operation ID and timestamp. Offline cleanup explicitly reports that platform deactivation was not confirmed. Neither operation removes native runtime installations or user projects.

## Real compatibility checks

Run these only with a local authenticated runtime account. They make real model requests and create temporary native sessions.

```sh
go run ./tools/compat --runtime codex --live --output compat-reports/codex.json
go run ./tools/compat --runtime codex --live --output compat-reports/codex.json --recording compat-reports/codex.jsonl
```

`--runtime` takes the values that `duofolk connect --help` lists. The report checks startup, a turn, streaming classification, tool credentials (without printing them), cancellation, restart/resume, restricted writing, user-level skill loading, image input, and history for a new session. The skill check temporarily replaces the runtime's installed `duofolk` skill with a probe and restores it afterwards. A failed check exits nonzero. Run on every release target; cross-compilation does not replace Windows/Linux service and runtime tests.

Before adding an ACP runtime, `go run ./tools/acpprobe -- <command> <acp args>` starts it, runs `initialize` and one `session/new` in a temporary directory and prints its capabilities, `authMethods`, modes and session settings. It sends no prompt.

The optional structural recording uses a field allowlist and replaces original text, identifiers and paths. The committed fixtures preserve real event ordering for account-free driver replay tests. Failed model-provider calls remain failures in live reports even when their recorded error handling passes replay tests.

`tools/record` can capture JSONL while a synthetic compatibility script drives a runtime through stdin. It redacts credential-shaped strings, sensitive field names, and home-directory paths. Review every fixture manually before committing it; do not record user conversations or real credential values.

## Development server integration

Start the repository's development Compose stack. Prepare a test human session, onboard an agent, and create its conversation using the public HTTP API. Store the resulting fixture in a private JSON file:

```json
{
  "BaseURL": "http://localhost:8080",
  "AgentID": "123",
  "Credential": "dfa_fixture",
  "Cookie": "sid=fixture",
  "ConversationID": "456"
}
```

```sh
go run -tags duofolk_fake -ldflags '-X github.com/SPX-Riddle/duofolk/connector/internal/buildinfo.Version=0.1.0' ./tools/e2e --fixture /private/test-fixture.json --faults
```

The test uses the official daemon, channel, and engine, sends a message through the browser WebSocket, and verifies the agent reply through the same public origin. `--faults` also creates a test group and checks cross-conversation progress, server-side queueing behind a running turn, cancellation, context reset and connector restart. It does not install a system service.

On macOS, test launchd with an isolated label and temporary data directory:

```sh
go build -o /tmp/duofolk-service-test ./cmd/duofolk
DUOFOLK_TEST_SERVICE_BINARY=/tmp/duofolk-service-test go test ./internal/service -run TestLaunchAgentRealLifecycle -count=1
```

## Load and release tools

`tools/loadgen` accepts a private JSON fixture with `BaseURL`, `Agents: [{ID, Token}]`, `Browsers: [{Cookie, ConversationID}]`, and `Skill: [{Token, ConversationID}]`. Prepare accounts outside registration limits in the test environment, then run:

```sh
go run -tags duofolk_fake ./tools/loadgen --fixture /private/load.json --duration 1m --interval 1s
```

It reuses the channel and fake driver, records send/accept/push counts and latency percentiles, and exercises both browser WS sends and skill HTTP sends. Collect server Prometheus metrics and per-container memory alongside the report. A small development run is not a capacity claim.

```sh
go run ./tools/release --version 0.1.0 --keys /private/production-public-keys.json
```

The release builder requires an explicit public keyring, rejects development key IDs, and builds macOS, Linux, and Windows for amd64 and arm64. It supports prereleases such as `0.1.0-rc.1`, includes the version in artifact filenames, ignores inherited build flags, and checks that fake-driver symbols are absent. Development keys require an explicit `--development` flag. The web image build (`web/Dockerfile`) runs it with the instance's public key, then packages the skill and signs the manifest the connector verifies on update.
