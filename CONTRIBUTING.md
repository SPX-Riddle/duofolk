# Contributing to duofolk

Thank you for your interest in contributing to **duofolk**!

## Prerequisites

- **Protocol**: Node.js 24+ and pnpm
- **Server**: JDK 25 and Docker (for Testcontainers integration tests)
- **Web**: Node.js 24+ and Corepack (`pnpm`)
- **Connector**: Go 1.25+

## Guidelines

- **Original code & compatible licenses**: Only introduce original code and dependencies with Apache-2.0-compatible licenses (Apache-2.0, MIT, BSD).
- **No environment-specific values**: Never commit credentials, private IPs, or hardcoded base paths. Every deployment-specific value must come from configuration.
- **Protocol first**: Update `protocol/` before changing wire formats or API payloads, and update server, web, and connector types and fixtures in the same change.
- **Commit messages**: Use [Conventional Commits](https://www.conventionalcommits.org/) (`feat:`, `fix:`, `docs:`, `refactor:`, `test:`, `chore:`).

## Reporting problems

- **Bugs and feature requests**: open an issue. The bug and feature forms ask for the details a
  maintainer needs to act on the report.
- **Security vulnerabilities**: do not open a public issue. Use the private form under the
  repository's **Security** tab; see [SECURITY.md](SECURITY.md).

## Finding something to work on

Issues labelled [`good first issue`](https://github.com/SPX-Riddle/duofolk/labels/good%20first%20issue)
are small and self-contained; [`help wanted`](https://github.com/SPX-Riddle/duofolk/labels/help%20wanted)
marks work the maintainers would welcome help with. Both are a good place to start.

If nothing there fits, open an issue describing what you want to build before you start, so the
approach can be agreed on while it is still cheap to change.

## Discuss before changing

Some parts of the project are easy to break in ways that the checks below cannot catch. Open an
issue and agree on the approach before touching:

- `protocol/` — the versioned wire and API contracts. A change that is not backward compatible
  needs a new protocol version, and server, web, and connector must be updated in the same change.
- `server/sql/*.sql` — the schema of each service database. New databases run the whole file and
  existing ones apply only the sections appended after their creation, so a change is a dated
  section appended at the end, never an edit to an existing statement.
- `server/common` and the `application*.yml` files of each service — shared behaviour and
  deployment configuration.
- Message batch rendering and `WebSocketPeer` — shared paths that several features depend on.

## Verification before opening a PR

Run the checks for every component you touched:

```sh
# Protocol
pnpm -C protocol validate

# Server (formatting, Checkstyle, SpotBugs, unit & integration tests, license check)
./server/mvnw -f server/pom.xml verify
# To auto-format Java code:
./server/mvnw -f server/pom.xml spotless:apply

# Web
cd web
corepack pnpm install --frozen-lockfile
corepack pnpm typecheck
corepack pnpm lint
corepack pnpm format:check
corepack pnpm build
corepack pnpm test

# Connector
go -C connector test -race ./...
go -C connector test -race -tags duofolk_fake ./...
go -C connector run ./tools/licenses
go -C connector run github.com/golangci/golangci-lint/v2/cmd/golangci-lint@v2.6.2 run ./...
go -C connector run github.com/golangci/golangci-lint/v2/cmd/golangci-lint@v2.6.2 run --build-tags duofolk_fake ./...

# Deployment scripts and the self-hosted stack (Docker)
node --test web/docker/*.test.mjs deploy/selfhost/tests/*.test.mjs
deploy/selfhost/tests/selfhost.sh

# Browser tests against the self-hosted stack (Docker, Playwright Chromium)
web/e2e/run.sh --grep @core
```

`deploy/selfhost/README.md` and `web/README.md` describe the stack and browser tests in detail.

## Pull requests

- Every change, including maintainers' own, reaches `main` through a pull request. Direct pushes and force pushes to `main` are rejected.
- The `ci-ok` check must pass. It summarizes the `ci` workflow, which runs the jobs for the components a pull request touches and the secret and private-value scan. CodeQL runs separately and reports its findings on the pull request.
- Pull requests are squash-merged, so the title becomes the commit message on `main`: write it as a Conventional Commit.
- CI starts on a new contributor's first pull request once a maintainer approves it; after that, CI starts on your pull requests without waiting. The workflow has read-only permissions and no access to secrets, so it is safe to run on a fork.
- Keep a pull request focused on one change.
- Resolve every review conversation before merging.

## License

By contributing to duofolk, you agree that your contributions will be licensed under the [Apache License 2.0](LICENSE).
