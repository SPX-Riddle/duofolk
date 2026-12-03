#!/bin/sh
set -eu
. /opt/duofolk/base-url.sh
# nginx validates CIDR syntax; character checks also prevent directive injection.
: > /tmp/admin-allow.conf
if [ -n "${ADMIN_ALLOW_CIDRS:-}" ]; then
  case "$ADMIN_ALLOW_CIDRS" in *[!a-fA-F0-9.:/,\ ]*) echo 'Invalid ADMIN_ALLOW_CIDRS' >&2; exit 1;; esac
  for cidr in $(printf '%s' "$ADMIN_ALLOW_CIDRS" | tr ',' ' '); do
    printf 'allow %s;\n' "$cidr" >> /tmp/admin-allow.conf
  done
  printf 'deny all;\n' >> /tmp/admin-allow.conf
fi
: > /tmp/trusted-proxies.conf
if [ -n "${TRUSTED_PROXIES:-}" ]; then
  case "$TRUSTED_PROXIES" in *[!a-fA-F0-9.:/,\ ]*) echo 'Invalid TRUSTED_PROXIES' >&2; exit 1;; esac
  for cidr in $(printf '%s' "$TRUSTED_PROXIES" | tr ',' ' '); do
    printf 'set_real_ip_from %s;\n' "$cidr" >> /tmp/trusted-proxies.conf
  done
  printf 'real_ip_header X-Forwarded-For;\nreal_ip_recursive on;\n' >> /tmp/trusted-proxies.conf
fi
: > /tmp/tls.conf
if [ -f /etc/duofolk/certs/fullchain.pem ] || [ -f /etc/duofolk/certs/privkey.pem ]; then
  test -s /etc/duofolk/certs/fullchain.pem && test -s /etc/duofolk/certs/privkey.pem || { echo 'Both TLS certificate and private key are required' >&2; exit 1; }
  printf 'listen 443 ssl;\nssl_certificate /etc/duofolk/certs/fullchain.pem;\nssl_certificate_key /etc/duofolk/certs/privkey.pem;\nssl_protocols TLSv1.2 TLSv1.3;\n' > /tmp/tls.conf
fi
export NGINX_ENVSUBST_FILTER='^DUOFOLK_'
exec /docker-entrypoint.sh "$@"
