#!/bin/sh
# Sourced by application and ingress entrypoints. Never evaluate PUBLIC_BASE_URL as shell code.
: "${PUBLIC_BASE_URL:?PUBLIC_BASE_URL must be set to the externally reachable instance URL}"
case "$PUBLIC_BASE_URL" in
  http://*) DUOFOLK_SCHEME=http; address=${PUBLIC_BASE_URL#http://} ;;
  https://*) DUOFOLK_SCHEME=https; address=${PUBLIC_BASE_URL#https://} ;;
  *) echo 'PUBLIC_BASE_URL must use http or https' >&2; exit 1 ;;
esac
DUOFOLK_HOST=${address%%/*}
case "$DUOFOLK_HOST" in ''|*[!a-zA-Z0-9.:[\]-]*) echo 'Invalid PUBLIC_BASE_URL host' >&2; exit 1 ;; esac
case "$address" in
  */*) DUOFOLK_BASE_PATH=/${address#*/} ;;
  *) DUOFOLK_BASE_PATH= ;;
esac
DUOFOLK_BASE_PATH=${DUOFOLK_BASE_PATH%/}
case "$DUOFOLK_BASE_PATH" in *[!a-zA-Z0-9/_-]*|*//* ) echo 'Invalid PUBLIC_BASE_URL path prefix' >&2; exit 1 ;; esac
if [ -n "${BASE_PATH:-}" ] && [ "$BASE_PATH" != "$DUOFOLK_BASE_PATH" ]; then
  echo 'BASE_PATH must match the path in PUBLIC_BASE_URL' >&2; exit 1
fi
export DUOFOLK_SCHEME DUOFOLK_HOST DUOFOLK_BASE_PATH
