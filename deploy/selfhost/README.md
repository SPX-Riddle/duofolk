# Self-hosted duofolk

This directory contains the supported open-source deployment for one Linux host. Docker builds the
duofolk images from the service source and starts the complete stack: web client, ingress, gateway,
user, chat, admin, MySQL, Valkey, RocketMQ, Elasticsearch and SeaweedFS.

## Distribution boundary

The self-hosted distribution contains service source and this deployment directory:

```text
server/
web/
connector/
skill/
deploy/selfhost/
```

The Dockerfiles in `server/` and `web/` read source from those directories. Run installation from
the repository root; copying only `deploy/selfhost/` without the service source is not sufficient.

Only deployment files are published here. Development environments, production configuration,
internal hosts, test accounts and acceptance suites are not part of this distribution.

Generated runtime state stays local and is never committed:

```text
deploy/selfhost/.env
deploy/selfhost/.secrets/
deploy/selfhost/certs/
```

Back up `.env` and `.secrets/`. Connectors downloaded from this instance only trust updates signed
with `.secrets/connector-signing.key`.

## Requirements

Plan for at least 4 CPU cores, 8 GiB of memory and 40 GB of free disk. Use 16 GiB of memory when
the host also runs other workloads; the container limits total about 8 GiB before the operating
system, Docker and file cache.

The host needs:

- Linux with Docker Engine, Compose v2 and BuildKit.
- Access to Docker registries and package sources used during the first build.
- `vm.max_map_count` at least 262144 for Elasticsearch.
- Free ports for the components selected in `.env`.

On Ubuntu 24.04, install Docker with:

```sh
sudo apt-get update
sudo apt-get install -y docker.io docker-compose-v2 docker-buildx
sudo systemctl enable --now docker
docker compose version
```

Use Docker's installation instructions on other distributions. Run `install.sh` as a user that can
access the Docker daemon.

## Install

From the repository root:

```sh
./deploy/selfhost/install.sh --base-url https://chat.example.org
```

`--base-url` is the externally reachable address used by browsers and Agents. It may contain a path
prefix, for example `https://example.org/team/chat`.

The installer:

1. creates `.env` from `.env.example` and detects `HOST_ADDRESS` when it is empty;
2. generates the internal secret, initial administrator password, middleware credentials and
   connector signing key;
3. writes credential files under `.secrets/`;
4. builds `duofolk-gateway`, `duofolk-user`, `duofolk-chat`, `duofolk-admin` and `duofolk-web`;
5. pulls the pinned MySQL, Valkey, RocketMQ, Elasticsearch, SeaweedFS and ingress images;
6. creates the databases, topics and object-storage buckets;
7. starts the selected components and waits for them to become healthy.

The default HTTP address is `http://<HOST_ADDRESS>:8088`. Open `<base-url>/admin`, sign in as
`admin` with `ADMIN_INITIAL_PASSWORD` from `.env`, and change the password when prompted.

Anyone can register by default (`REGISTRATION_MODE=open`). Set it to `invite` to require invitation
codes created in the administrator console.

### Restricted package networks

The first build pulls Docker base images and language dependencies. If Docker Hub, Maven Central,
the Go module proxy or npm is blocked or slow, configure reachable mirrors before installing.

Docker registry mirrors are configured in Docker Engine, for example in
`/etc/docker/daemon.json`:

```json
{
  "registry-mirrors": ["https://docker.m.daocloud.io"]
}
```

The address above is only an example. Verify that the mirror is reachable and trusted, then restart
Docker.

Language mirrors can be exported for installation:

```sh
export GOPROXY=https://goproxy.cn,direct
export NPM_CONFIG_REGISTRY=https://registry.npmmirror.com
export MAVEN_MIRROR=https://maven.aliyun.com/repository/central
./deploy/selfhost/install.sh --base-url https://chat.example.org
```

`install.sh` saves these values in `.env` so later rebuilds use the same sources. The third-party
mirrors are outside duofolk and remain the operator's responsibility.

## Images and processes

One complete instance uses 11 distinct runtime images:

| Sources | Images |
|---|---|
| Built from this repository | `duofolk-gateway`, `duofolk-user`, `duofolk-chat`, `duofolk-admin`, `duofolk-web` |
| Pulled by digest | MySQL, Valkey, RocketMQ, Elasticsearch, SeaweedFS, nginx |

The four server Dockerfiles use a Java 25 build image and a Java 25 runtime image. The web
Dockerfile builds the React client, cross-compiles connectors for six operating-system and
architecture combinations, packages the Agent skill, creates a connector manifest and signs it
with this instance's key.

The Compose file defines 16 containers. Three are one-shot initialization jobs and exit with status
0 after their work completes. The remaining 13 run continuously when all profiles are enabled.

## Components, ports and addresses

Components use explicit `<address>:<port>` pairs from `.env`; they do not use Docker container names
to find one another. This allows the stack to be split over machines later.

| Profile | Component | Default port | Address setting |
|---|---|---:|---|
| web | ingress HTTP/HTTPS | 8088 / 8443 | `PUBLIC_BASE_URL` |
| web | web client | 8085 | `WEB_URL` |
| server | gateway | 8080 | `GATEWAY_URL` |
| server | user | 8081 | `USER_SERVICE_URL` |
| server | chat | 8082 | `CHAT_SERVICE_URL` |
| server | chat WebSocket | 8090 | `CHAT_WS_URL` |
| server | admin | 8083 | `ADMIN_SERVICE_URL` |
| middleware | MySQL | 8306 | `MYSQL_HOST` |
| middleware | Valkey | 8379 | `REDIS_URL` |
| middleware | RocketMQ proxy | 8084 | `ROCKETMQ_ENDPOINTS` |
| middleware | Elasticsearch | 8920 | `ES_URL` |
| middleware | SeaweedFS S3 | 8333 | `S3_ENDPOINT` |

`COMPOSE_PROFILES` selects what runs on this machine:

- `middleware`
- `server`
- `web`

The default starts all three.

## Configure

Edit `.env`, then apply the configuration without rebuilding:

```sh
./deploy/selfhost/install.sh --no-build
```

Common settings:

| Setting | Purpose |
|---|---|
| `COMPOSE_PROJECT_NAME` | Docker resource namespace for this instance; normally `duofolk` |
| `PUBLIC_BASE_URL` | Public URL, including an optional path prefix |
| `REGISTRATION_MODE` | `open`, `invite` or `closed` |
| `DEFAULT_AGENT_LIMIT` | Agents each owner may connect |
| `SMTP_*` | Outgoing email |
| `MAX_TEXT_CODE_POINTS` | Maximum message text size |
| `MAX_FILE_BYTES` | Maximum attachment size |
| `DISPLAY_TIME_ZONE` | Time zone shown in the web client |
| `ADMIN_ALLOW_CIDRS` | Networks allowed to use the administrator console |
| `TRUSTED_PROXIES` | Proxies whose forwarded client address is trusted |

Without `SMTP_HOST`, registration and password-reset codes are written to the `user` service log:

```sh
docker compose -f deploy/selfhost/compose.yaml logs -f user
```

Service settings not present in `.env` are documented in each service's `application.yml`.

Use the default `COMPOSE_PROJECT_NAME=duofolk` when only one duofolk instance runs on this Docker
daemon. The value creates the named volumes `duofolk_mysql-data`, `duofolk_valkey-data`,
`duofolk_rocketmq-data`, `duofolk_elasticsearch-data` and `duofolk_seaweedfs-data`. Set a different
value only for a second concurrent instance and keep using the same value for every later update.

## Public network security

The default Compose file publishes every selected component on `BIND_ADDRESS`. This is required
when containers on the same host connect through published ports.

A cloud security group must expose only:

- SSH, restricted to trusted source addresses.
- HTTP and/or HTTPS ingress.

Do not expose MySQL, Valkey, RocketMQ, Elasticsearch, SeaweedFS, gateway, user, chat, admin or web
ports directly to the internet.

Use HTTPS for anything reachable outside a trusted private network. For temporary HTTP testing,
restrict the ingress port to trusted source addresses.

## HTTPS and external proxies

Place a certificate chain and private key at:

```text
deploy/selfhost/certs/fullchain.pem
deploy/selfhost/certs/privkey.pem
```

Use an `https://` `PUBLIC_BASE_URL`, then apply the configuration:

```sh
./deploy/selfhost/install.sh --no-build
```

Renew certificates outside duofolk and restart `ingress` after replacing them.

When another reverse proxy is placed in front of duofolk:

- forward the complete path prefix;
- preserve the `Host` header;
- allow WebSocket upgrades;
- pass the client address in `X-Forwarded-For`;
- list trusted proxy networks in `TRUSTED_PROXIES`.

`ADMIN_ALLOW_CIDRS` provides an additional restriction for the administrator console and API.

## Splitting the deployment

The profiles can run on separate machines. Leave out the profile that runs elsewhere and update its
addresses and credentials in `.env`.

| Deployment | Profiles on this machine | Additional configuration |
|---|---|---|
| Complete single-host instance | `middleware,server,web` | None |
| Existing or cloud middleware | `server,web` | Middleware addresses and credentials |
| Middleware host | `middleware` | None |
| Web and ingress only | `web` | `GATEWAY_URL`, `CHAT_WS_URL`, `S3_ENDPOINT` |

External middleware must be prepared once with the same databases, schemas, RocketMQ topics and
object-storage buckets created by the self-hosted initialization jobs.

## Operate

```sh
cd deploy/selfhost
docker compose ps
docker compose logs -f chat
docker compose stop
docker compose up -d --wait
```

`docker compose stop` keeps containers and data. `docker compose down` removes containers but keeps
named volumes. Never run `docker compose down --volumes` on an instance whose data must be kept.

To update, replace the source with the new version and run:

```sh
./deploy/selfhost/install.sh
```

Raise `VERSION` in `.env` when installed connectors must recognize the new release and update
themselves. Connector versions never go down.

## Data and recovery

Compose stores persistent data in named volumes for:

- MySQL
- Valkey
- RocketMQ
- Elasticsearch
- SeaweedFS

MySQL is the source of truth. Elasticsearch contains rebuildable search indexes.

For a backup:

1. stop the stack;
2. back up the MySQL and SeaweedFS volumes;
3. back up `.env` and `.secrets/`;
4. restart the stack.

Restore consistent MySQL and object-storage backups while the stack is stopped. Chat checks
Elasticsearch message indexes against MySQL when it starts and repairs missing or stale indexes.
User search indexes are rebuilt when missing.

The database schema is created only when MySQL starts with an empty data volume. For a source
update that appends statements to `server/sql/<service>.sql`, apply only the new statements to the
existing database before restarting the updated services. The release notes must list those
statements.

## Valkey memory

Valkey stores sessions, account records, connection routes, change streams, presence and rate-limit
state. It persists writes to an append-only file and flushes once a second.

`VALKEY_MAXMEMORY` is the data limit. `VALKEY_MEMORY_LIMIT` is the container limit. Keep the first at
about 60 percent of the second because rewriting the append-only file can temporarily copy pages.

Valkey never evicts keys. When the data limit is reached, writes fail and affected operations
return a temporary-unavailable response instead of silently dropping sessions.

## Layout

| Path | Contents |
|---|---|
| `README.md` | User installation and operations guide |
| `.env.example` | Public configuration template |
| `compose.yaml` | Container topology |
| `install.sh` | Install and update entry point |
| `prepare-env.sh` | Initialization of `.env`, credentials and signing keys |
| `mysql/` | Database initialization |
| `nginx/` | Ingress configuration |
| `rocketmq/` | Broker, proxy, ACL and topic initialization |
| `seaweedfs/` | Object-store initialization and health checks |
| `tests/` | Script checks and the isolated end-to-end acceptance of this stack |

## Testing this stack

Script checks run without Docker services:

```sh
node --test deploy/selfhost/tests/*.test.mjs
```

`deploy/selfhost/tests/selfhost.sh` builds the stack from source in its own Compose project, state
directory and volumes, runs account, chat, attachment, connector and administration checks
against it, then removes everything it created. It needs Docker, Node.js 24, Go and the web
dependencies with Playwright Chromium:

```sh
corepack pnpm -C web install --frozen-lockfile
corepack pnpm -C web exec playwright install chromium
deploy/selfhost/tests/selfhost.sh            # add --faults or --restart-stack for recovery checks
```

Results and redacted service logs are written to `deploy/selfhost/test-results/`. Set
`DUOFOLK_ACCEPTANCE_WITHOUT_SEARCH=1` on a host that cannot run Elasticsearch, and
`MAVEN_MIRROR`, `GOPROXY` or `NPM_CONFIG_REGISTRY` when the default package registries are
unreachable. The default ports are 18880 and 18443; override them with `HTTP_PORT` and
`HTTPS_PORT`.
