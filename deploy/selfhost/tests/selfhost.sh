#!/bin/sh
# Acceptance of the self-hosted stack exactly as deploy/selfhost builds it from source, in an
# isolated Compose project with its own state directory and volumes, removed afterwards.
# Arguments are passed to selfhost-smoke.mjs (for example --faults or --restart-stack).
set -eu
repo=$(CDPATH='' cd -- "$(dirname -- "$0")/../../.." && pwd)
cd "$repo"
state=$(mktemp -d "${TMPDIR:-/tmp}/duofolk-selfhost-test.XXXXXX")
project="duofolk-selfhost-test-$$"
file="$repo/deploy/selfhost/compose.yaml"
host_file="$repo/deploy/selfhost/tests/selfhost-host.yaml"
results="$repo/deploy/selfhost/test-results"
mkdir -p "$results" "$state/certs"
export HTTP_PORT="${HTTP_PORT:-18880}" HTTPS_PORT="${HTTPS_PORT:-18443}"
export PUBLIC_BASE_URL="${PUBLIC_BASE_URL:-http://127.0.0.1:$HTTP_PORT/team/chat}"
# Edited in place: later .env lines refer to HOST_ADDRESS and DOCKER_GATEWAY. Containers reach
# these published ports through the Docker host gateway, so they cannot bind only to loopback.
sed -e 's#^BIND_ADDRESS=.*#BIND_ADDRESS=0.0.0.0#' -e 's#^HOST_ADDRESS=.*#HOST_ADDRESS=host.docker.internal#' \
  -e 's#^DOCKER_SUBNET=.*#DOCKER_SUBNET=172.29.0.0/24#' -e 's#^DOCKER_GATEWAY=.*#DOCKER_GATEWAY=172.29.0.1#' \
  deploy/selfhost/.env.example > "$state/.env.example"
printf 'DUOFOLK_STATE=%s\n' "$state" >> "$state/.env.example"
sh deploy/selfhost/prepare-env.sh "$state" >/dev/null
# Later lines win in Compose env files.
printf 'PUBLIC_BASE_URL=%s\nHTTP_PORT=%s\nHTTPS_PORT=%s\n' "$PUBLIC_BASE_URL" "$HTTP_PORT" "$HTTPS_PORT" >> "$state/.env"
# Package mirrors from the caller's environment, for networks that cannot reach the defaults.
for mirror in MAVEN_MIRROR GOPROXY NPM_CONFIG_REGISTRY; do
  eval "value=\${$mirror:-}"
  if [ -n "$value" ]; then printf '%s=%s\n' "$mirror" "$value" >> "$state/.env"; fi
done
VERSION=$(sed -n 's/^VERSION=//p' "$state/.env" | tail -n 1)
export VERSION
if [ "${DUOFOLK_TEST_TLS:-0}" = 1 ]; then
  cat > "$state/cert.conf" <<'CERT'
[req]
distinguished_name=subject
x509_extensions=extensions
prompt=no
[subject]
CN=localhost
[extensions]
subjectAltName=DNS:localhost,IP:127.0.0.1
basicConstraints=critical,CA:TRUE
keyUsage=critical,digitalSignature,keyEncipherment,keyCertSign
CERT
  openssl req -x509 -newkey rsa:2048 -nodes -days 1 -config "$state/cert.conf" \
    -keyout "$state/certs/privkey.pem" -out "$state/certs/fullchain.pem" >/dev/null 2>&1
  export DUOFOLK_TEST_CA="$state/certs/fullchain.pem"
fi
compose() { docker compose -p "$project" --env-file "$state/.env" -f "$file" -f "$host_file" "$@"; }
# The image build reads the instance signing key from the state directory outside the build
# context; allow that file access instead of prompting for it.
export BUILDX_BAKE_ENTITLEMENTS_FS="${BUILDX_BAKE_ENTITLEMENTS_FS:-0}"
cleanup() {
  compose logs --no-color 2>/dev/null | sed -E 's/(code=)[0-9]{6}/\1[REDACTED]/g; s/(dfa_|dfc_|dft_)[A-Za-z0-9_]+/[REDACTED]/g; s/(capability|signature|ticket)=[^ &"]+/\1=[REDACTED]/g' > "$results/compose.log" || true
  compose down --volumes --remove-orphans >/dev/null 2>&1 || true
  rm -rf "$state"
}
trap cleanup EXIT
trap 'exit 130' INT TERM
# Package registries rate-limit shared CI addresses; retry the image build before giving up.
attempt=1
until compose build; do
  if [ "$attempt" -ge 3 ]; then exit 1; fi
  echo "Image build failed (attempt $attempt of 3); retrying in 30 seconds" >&2
  attempt=$((attempt + 1))
  sleep 30
done
# Readiness is polled rather than left to `compose up --wait` so that
# DUOFOLK_ACCEPTANCE_WITHOUT_SEARCH=1 can leave Elasticsearch out on a host that cannot run it.
compose up -d
required=$(compose config --services | grep -vx elasticsearch)
if [ "${DUOFOLK_ACCEPTANCE_WITHOUT_SEARCH:-0}" = 1 ]; then
  echo "DUOFOLK_ACCEPTANCE_WITHOUT_SEARCH=1: not waiting for Elasticsearch; search checks are skipped" >&2
else
  required="$required elasticsearch"
fi
deadline=$(( $(date +%s) + 600 ))
failed=""
while :; do
  pending=""
  for service in $required; do
    # Ready: a passing health check, running without one, or a one-shot job that exited 0.
    status=$(docker inspect -f \
      '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}-{{.State.ExitCode}}{{end}}' \
      "$project-$service-1" 2>/dev/null || echo missing)
    case "$status" in
      healthy | running-0 | exited-0) ;;
      unhealthy | exited-*) failed="$service ($status)"; break 2 ;;
      *) pending="$pending $service" ;;
    esac
  done
  [ -z "$pending" ] && break
  if [ "$(date +%s)" -ge "$deadline" ]; then
    failed="$pending (not ready after 600s)"
    break
  fi
  sleep 5
done
if [ -n "$failed" ]; then
  compose ps --all
  echo "selfhost acceptance: services not ready: $failed" >&2
  case "$failed" in
    *elasticsearch*)
      echo "Elasticsearch must be healthy. On a host that cannot run it, set DUOFOLK_ACCEPTANCE_WITHOUT_SEARCH=1 to skip the search checks." >&2 ;;
  esac
  exit 1
fi
mkdir -p web/.cache
# Report the deployed version, as a downloaded connector would, so the server's version policy is exercised.
go -C connector build -tags duofolk_fake -ldflags "-X github.com/SPX-Riddle/duofolk/connector/internal/buildinfo.Version=$VERSION" -o "$repo/web/.cache/web-fixture" ./tools/web-fixture
DUOFOLK_DEPLOY_PROJECT="$project" DUOFOLK_DEPLOY_FILE="$file" DUOFOLK_DEPLOY_HOST_FILE="$host_file" \
  DUOFOLK_DEPLOY_ENV="$state/.env" \
  DUOFOLK_ACCEPTANCE_ISOLATED=1 DUOFOLK_TEST_RESULTS="$results" node deploy/selfhost/tests/selfhost-smoke.mjs "$@"
