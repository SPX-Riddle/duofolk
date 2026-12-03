#!/bin/sh
# Prepares <directory>/.env and <directory>/.secrets for a deployment from <directory>/.env.example.
# Empty credentials get random values; existing values and keys are kept. Requires Docker.
set -eu
umask 077
dir=$(CDPATH='' cd -- "${1:?Pass the deployment directory}" && pwd)
env_file="$dir/.env"
secrets="$dir/.secrets"
[ -f "$env_file" ] || cp "$dir/.env.example" "$env_file"
# Settings added to .env.example after the first install are appended with their defaults.
while IFS= read -r line; do
  case "$line" in ''|'#'*) continue ;; esac
  grep -q "^${line%%=*}=" "$env_file" || printf '%s\n' "$line" >> "$env_file"
done < "$dir/.env.example"
tool_image=node:24-alpine@sha256:8a32c8cf649a49915a66e81e7a609223c708d0adabf288ee3f4077d765542f85
node_eval() { docker run --rm "$tool_image" node -e "$1"; }

value() { sed -n "s/^$1=//p" "$env_file" | tail -n 1; }
set_if_empty() {
  key=$1 new=$2
  if grep -q "^$key=" "$env_file"; then
    [ -n "$(value "$key")" ] && return
    sed "s#^$key=.*#$key=$new#" "$env_file" > "$env_file.tmp" && mv "$env_file.tmp" "$env_file"
  else
    printf '%s=%s\n' "$key" "$new" >> "$env_file"
  fi
}

# Generate every credential on first install. The middleware containers and services share each
# value, so independent defaults would either be too weak or break when only one value is changed.
random=$(node_eval 'for (let i = 0; i < 9; i++) console.log(require("crypto").randomBytes(32).toString("hex"))')
set_if_empty INTERNAL_SECRET "$(printf '%s\n' "$random" | sed -n 1p)"
set_if_empty ADMIN_INITIAL_PASSWORD "$(printf '%s\n' "$random" | sed -n 2p | cut -c1-24)"
set_if_empty MYSQL_PASSWORD "$(printf '%s\n' "$random" | sed -n 3p)"
set_if_empty REDIS_PASSWORD "$(printf '%s\n' "$random" | sed -n 4p)"
set_if_empty ES_PASSWORD "$(printf '%s\n' "$random" | sed -n 5p)"
set_if_empty ROCKETMQ_ACCESS_KEY "$(printf '%s\n' "$random" | sed -n 6p)"
set_if_empty ROCKETMQ_SECRET_KEY "$(printf '%s\n' "$random" | sed -n 7p)"
set_if_empty S3_ACCESS_KEY "$(printf '%s\n' "$random" | sed -n 8p)"
set_if_empty S3_SECRET_KEY "$(printf '%s\n' "$random" | sed -n 9p)"
chmod 600 "$env_file"

mkdir -p "$secrets/connector-keys"
chmod 700 "$secrets"
for key in S3_ACCESS_KEY S3_SECRET_KEY ROCKETMQ_ACCESS_KEY ROCKETMQ_SECRET_KEY; do
  case "$(value "$key")" in *[!a-zA-Z0-9_+=/-]*) echo "$key contains unsupported characters" >&2; exit 1;; esac
done
printf '{"identities":[{"name":"server","credentials":[{"accessKey":"%s","secretKey":"%s"}],"actions":["Admin","Read","Write","List","Tagging"]},{"name":"anonymous","actions":["Read:avatars"]}]}\n' \
  "$(value S3_ACCESS_KEY)" "$(value S3_SECRET_KEY)" > "$secrets/s3.json"
printf 'accounts:\n  - accessKey: "%s"\n    secretKey: "%s"\n    admin: true\n    defaultTopicPerm: PUB|SUB\n    defaultGroupPerm: SUB\n' \
  "$(value ROCKETMQ_ACCESS_KEY)" "$(value ROCKETMQ_SECRET_KEY)" > "$secrets/plain_acl.yml"
printf 'accessKey: "%s"\nsecretKey: "%s"\n' "$(value ROCKETMQ_ACCESS_KEY)" "$(value ROCKETMQ_SECRET_KEY)" > "$secrets/tools.yml"
chmod 600 "$secrets/s3.json"
# The non-root broker reads these bind-mounted files; the private directory protects them on the host.
chmod 644 "$secrets/plain_acl.yml" "$secrets/tools.yml"

# Connectors downloaded from this instance only accept updates signed with this key. Back it up.
if [ ! -s "$secrets/connector-signing.key" ]; then
  pair=$(node_eval 'const c = require("crypto"); const k = c.generateKeyPairSync("ed25519");
    console.log(k.privateKey.export({ format: "der", type: "pkcs8" }).subarray(-32).toString("base64"));
    console.log(k.publicKey.export({ format: "der", type: "spki" }).subarray(-32).toString("base64"));')
  printf '%s\n' "$pair" | sed -n 1p > "$secrets/connector-signing.key"
  printf '{"instance":"%s"}\n' "$(printf '%s\n' "$pair" | sed -n 2p)" > "$secrets/connector-keys/public.json"
  chmod 600 "$secrets/connector-signing.key"
fi
printf 'Prepared %s and %s\n' "$env_file" "$secrets"
