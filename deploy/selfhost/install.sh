#!/bin/sh
# Installs or updates a self-hosted duofolk instance from this source checkout.
# Requires Docker with Compose v2 and BuildKit; everything else is built inside Docker.
set -eu
dir=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
usage() {
  cat <<'USAGE'
Usage: ./install.sh [--base-url URL] [--no-build]

  --base-url URL  Public address of the instance, saved as PUBLIC_BASE_URL in .env.
  --no-build      Start with the images built earlier.

Run again after updating the source to rebuild and restart. Data volumes, .env and .secrets are kept.
USAGE
}
base_url='' build=1
while [ $# -gt 0 ]; do
  case "$1" in
    --base-url) base_url=${2:?--base-url needs a value}; shift 2 ;;
    --no-build) build=0; shift ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; exit 2 ;;
  esac
done
docker compose version >/dev/null 2>&1 || { echo 'Docker with Compose v2 is required' >&2; exit 1; }

sh "$dir/prepare-env.sh" "$dir"
env_file="$dir/.env"
for key in MAVEN_MIRROR GOPROXY NPM_CONFIG_REGISTRY; do
  eval "value=\${$key:-}"
  if [ -n "$value" ]; then
    sed "s#^$key=.*#$key=$value#" "$env_file" > "$env_file.tmp" && mv "$env_file.tmp" "$env_file"
  fi
done
if [ -n "$base_url" ]; then
  case "$base_url" in http://*|https://*) ;; *) echo '--base-url must start with http:// or https://' >&2; exit 2 ;; esac
  case "$base_url" in *[!a-zA-Z0-9:/._~-]*) echo '--base-url contains unsupported characters' >&2; exit 2 ;; esac
  sed "s#^PUBLIC_BASE_URL=.*#PUBLIC_BASE_URL=$base_url#" "$env_file" > "$env_file.tmp" && mv "$env_file.tmp" "$env_file"
fi
public_url=$(sed -n 's/^PUBLIC_BASE_URL=//p' "$env_file" | tail -n 1)
[ -n "$public_url" ] || { echo 'Set PUBLIC_BASE_URL in .env or pass --base-url' >&2; exit 1; }
if [ -z "$(sed -n 's/^HOST_ADDRESS=//p' "$env_file" | tail -n 1)" ]; then
  # The first reported address; machines with several interfaces may need another one.
  host=$(hostname -I 2>/dev/null | awk '{print $1}')
  [ -n "$host" ] || host=$(ipconfig getifaddr en0 2>/dev/null || true)
  [ -n "$host" ] || { echo 'Set HOST_ADDRESS in .env to the address other machines use for this one' >&2; exit 1; }
  sed "s#^HOST_ADDRESS=.*#HOST_ADDRESS=$host#" "$env_file" > "$env_file.tmp" && mv "$env_file.tmp" "$env_file"
  echo "HOST_ADDRESS=$host (edit .env if other machines reach this one at another address)"
fi
mkdir -p "$dir/certs"

cd "$dir"
if [ "$build" = 1 ]; then docker compose build; fi
docker compose up -d --remove-orphans --wait --wait-timeout 600
admin=$(sed -n 's/^ADMIN_INITIAL_USERNAME=//p' "$env_file" | tail -n 1)
printf '\nduofolk is running at %s\n' "$public_url"
printf 'Administrator console: %s/admin (user %s, initial password ADMIN_INITIAL_PASSWORD in .env)\n' "$public_url" "${admin:-admin}"
printf 'Keep a backup of .env and .secrets; connectors only accept updates signed with .secrets/connector-signing.key.\n'
