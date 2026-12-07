#!/usr/bin/env bash
# Runs the browser suite against the self-hosted stack built from source, in its own Compose
# project, state directory and volumes, all removed afterwards. Arguments go to Playwright.
set -euo pipefail
cd "$(dirname "$0")/../.."
repo_root="$PWD"
(cd web && corepack pnpm build)
state=$(mktemp -d "${TMPDIR:-/tmp}/duofolk-web-e2e.XXXXXX")
# Every docker compose call, including the specs reading verification codes from service logs,
# addresses this project through these variables.
export COMPOSE_PROJECT_NAME="duofolk-web-e2e-$$"
export COMPOSE_FILE="$repo_root/deploy/selfhost/compose.yaml:$repo_root/deploy/selfhost/tests/test.yaml"
export COMPOSE_ENV_FILES="$state/.env"
# The image build reads the instance signing key from the state directory outside the build
# context; allow that file access instead of prompting for it.
export BUILDX_BAKE_ENTITLEMENTS_FS="${BUILDX_BAKE_ENTITLEMENTS_FS:-0}"
# Set only on a host that cannot run Elasticsearch: it is not awaited and search checks are skipped.
without_search="${DUOFOLK_ACCEPTANCE_WITHOUT_SEARCH:-0}"
DUOFOLK_E2E_ADMIN_PASSWORD="$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')"
export DUOFOLK_E2E_ADMIN_PASSWORD
# The Vite servers started by Playwright proxy to the gateway on localhost:8080. Containers reach
# the published middleware ports through the Docker host gateway, so they cannot bind only to
# loopback; the management ports in test.yaml stay on loopback.
sed -e "s#^COMPOSE_PROJECT_NAME=.*#COMPOSE_PROJECT_NAME=$COMPOSE_PROJECT_NAME#" \
  -e 's#^PUBLIC_BASE_URL=.*#PUBLIC_BASE_URL=http://localhost:8080#' \
  -e 's#^BIND_ADDRESS=.*#BIND_ADDRESS=0.0.0.0#' -e 's#^HOST_ADDRESS=.*#HOST_ADDRESS=host.docker.internal#' \
  -e 's#^DOCKER_SUBNET=.*#DOCKER_SUBNET=172.28.0.0/24#' -e 's#^DOCKER_GATEWAY=.*#DOCKER_GATEWAY=172.28.0.1#' \
  -e "s#^ADMIN_INITIAL_PASSWORD=.*#ADMIN_INITIAL_PASSWORD=$DUOFOLK_E2E_ADMIN_PASSWORD#" \
  deploy/selfhost/.env.example > "$state/.env.example"
printf 'DUOFOLK_STATE=%s\n' "$state" >> "$state/.env.example"
sh deploy/selfhost/prepare-env.sh "$state" >/dev/null
# Package mirrors from the caller's environment, for networks that cannot reach the defaults.
for mirror in MAVEN_MIRROR GOPROXY NPM_CONFIG_REGISTRY; do
  value="${!mirror:-}"
  if [[ -n $value ]]; then printf '%s=%s\n' "$mirror" "$value" >> "$state/.env"; fi
done
cleanup() {
  cd "$repo_root"
  mkdir -p web/test-results
  docker compose logs --no-color 2>/dev/null | sed -E 's/(code=)[0-9]{6}/\1[REDACTED]/g; s/(dfa_|dfc_|dft_)[A-Za-z0-9_]+/[REDACTED]/g' > web/test-results/services.log || true
  docker compose down --volumes --rmi local --remove-orphans >/dev/null 2>&1 || true
  rm -rf "$state"
}
trap cleanup EXIT
trap 'exit 130' INT TERM
# Package registries rate-limit shared CI addresses; retry the image build before giving up.
for attempt in 1 2 3; do
  docker compose build && break
  if [[ $attempt == 3 ]]; then exit 1; fi
  echo "Image build failed (attempt $attempt of 3); retrying in 30 seconds" >&2
  sleep 30
done
if [[ $without_search == 1 ]]; then
  echo "DUOFOLK_ACCEPTANCE_WITHOUT_SEARCH=1: not waiting for Elasticsearch; search checks are skipped" >&2
  # compose `--wait` would also wait for Elasticsearch; poll the services' readiness instead.
  docker compose up -d
  deadline=$((SECONDS + 600))
  until [[ $(curl -sf http://127.0.0.1:18080/actuator/health/readiness >/dev/null; echo $?)$(
      curl -sf http://127.0.0.1:18081/actuator/health/readiness >/dev/null; echo $?)$(
      curl -sf http://127.0.0.1:18082/actuator/health/readiness >/dev/null; echo $?)$(
      curl -sf http://127.0.0.1:18083/actuator/health/readiness >/dev/null; echo $?) == 0000 ]]; do
    if [[ $SECONDS -ge $deadline ]]; then
      docker compose ps --all
      exit 1
    fi
    sleep 3
  done
elif ! docker compose up -d --wait --wait-timeout 600; then
  docker compose ps --all
  search=$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' \
    "$COMPOSE_PROJECT_NAME-elasticsearch-1" 2>/dev/null || echo missing)
  if [[ $search != healthy ]]; then
    echo "Elasticsearch is $search; it must be healthy. On a host that cannot run it, set DUOFOLK_ACCEPTANCE_WITHOUT_SEARCH=1 to skip the search checks." >&2
  fi
  exit 1
fi
cd web
corepack pnpm exec playwright test "$@"
