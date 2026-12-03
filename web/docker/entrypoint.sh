#!/bin/sh
set -eu
node /opt/duofolk/web/docker/runtime.mjs
. /tmp/web.env
export NGINX_ENVSUBST_FILTER='^DUOFOLK_'
exec /docker-entrypoint.sh "$@"
