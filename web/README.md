# Web client

React, TypeScript and Vite client for duofolk, including human and Agent chat,
contacts, account settings, Agent onboarding and owner management, and a separately
loaded administrator interface. The implementation follows the versioned contracts
in `protocol/`.

## Development

Use Node 24 and the pnpm version pinned in `package.json`. When using Corepack,
run it from this directory so it selects the project's pinned version.

```sh
cd web
corepack pnpm install --frozen-lockfile
corepack pnpm dev
```

Start the backend services first (see `deploy/selfhost/README.md`). The default frontend is `http://127.0.0.1:5173/chat/`.

Development and preview server settings are in `.env.development`; override them in
`.env.development.local` or the environment. `DUOFOLK_FILE_BASE_URL` (default: the gateway
URL) and `DUOFOLK_GATEWAY_ORIGIN` (default: the gateway URL origin) are optional. Production
images read none of these: the container renders `config.js` from the variables in
`deploy/selfhost/.env.example` when it starts.

The proxy translates only requests from the local frontend origin. Foreign
origins are left intact for the gateway to reject. It rewrites the upstream
cookie path to the frontend mount path and proxies both HTTP and WebSocket
traffic through the gateway. No credentials belong in frontend configuration.

## Verification

```sh
corepack pnpm typecheck
corepack pnpm lint
corepack pnpm format:check
corepack pnpm build
corepack pnpm test
```

`pnpm test` also checks locale keys and placeholders, production dependency licenses and,
after `pnpm build`, the production bundle.

## Browser tests

The Playwright suite in `e2e/` drives the real stack: public APIs, cookies, WebSockets, MySQL,
Valkey, RocketMQ, Elasticsearch and object storage. Run it from the repository root:

```sh
corepack pnpm -C web install --frozen-lockfile
corepack pnpm -C web exec playwright install chromium
web/e2e/run.sh
# Only the authentication and private-chat slice that pull requests run:
web/e2e/run.sh --grep @core
```

The runner builds the self-hosted stack from source with the test controls in
`deploy/selfhost/tests/test.yaml`, in its own Compose project, state directory and volumes, and
removes them afterwards. It publishes the gateway on port 8080 and the management ports
18080–18083 on loopback, so stop anything else using them first, and do not run two copies at
once. Use `PLAYWRIGHT_CHANNEL=chrome` to run with an installed Chrome instead of Playwright
Chromium. Set `MAVEN_MIRROR`, `GOPROXY` or `NPM_CONFIG_REGISTRY` when the default package
registries are unreachable.

Each run generates a random initial administrator password for its instance, and the
administrator test changes it. On a host that cannot run Elasticsearch, set
`DUOFOLK_ACCEPTANCE_WITHOUT_SEARCH=1`: the runner then does not wait for it and the steps that
search for users are skipped, so the run is not a complete acceptance.

Pull request CI runs `@core`; the nightly run executes the complete suite. Reports,
screenshots and redacted service logs are written to the ignored `test-results/`; failure
traces can contain short-lived test credentials, so treat them as private diagnostics.

## Contracts and deployment boundary

`src/shared/protocol/` holds the wire types, protocol constants and the runtime checks of
server payloads. They are maintained by hand from the specification in `../protocol/`; update
them together with a protocol change.

The application keeps credentials in HttpOnly cookies, and protected data in
memory. Only the interface language is stored in `localStorage`.

`dist/index.html` contains `__DUOFOLK_BASE_PATH__` placeholders for the config and
asset URLs. A deployment must replace them, generate `config.js`, and provide
SPA fallbacks, appropriate caching and CSP headers. The image built by `Dockerfile` does this
at container start (`docker/entrypoint.sh`, `docker/runtime.mjs`) and also serves the connector
downloads signed with the instance key (`docker/release.mjs`); see `deploy/selfhost/`. The
Vite preview plugin performs the replacement for local build acceptance; it is not a production
web server. `node --test web/docker/*.test.mjs` checks the image scripts.

The runtime file is a JSON assignment:

```js
window.__DUOFOLK_CONFIG__ = {
  basePath: '/chat',
  apiBaseUrl: '/chat',
  wsBaseUrl: '',
  displayTimeZone: 'Asia/Shanghai',
  registrationMode: 'open',
  version: 'development',
};
```

It can also supply `limits`, using the fields in the protocol's web welcome.
Welcome validates and updates the effective limits and display time zone.
Version checks parse the config assignment as JSON without executing its code.

For development proxying only, `fileProxyBaseUrl` maps that explicitly configured
instance's signed attachment endpoints and avatar URLs to the frontend prefix.
External S3 URLs are preserved. Production deployments normally omit this field.

The current visual baseline uses CSS Modules next to each component, shared classes in
`src/styles/global.css`, and Radix.
