#!/bin/sh
set -eu
: "${ROCKETMQ_NAMESRV_ADDR:?ROCKETMQ_NAMESRV_ADDR must be set}"
topics=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)/topics.tsv
while read -r topic kind; do
  case "$topic" in ''|'#'*) continue;; esac
  attempt=0
  while :; do
    result=$(sh mqadmin updateTopic -n "$ROCKETMQ_NAMESRV_ADDR" -c DefaultCluster -t "$topic" -a "+message.type=$kind" 2>&1) || result=''
    # mqadmin may report an exception or an empty cluster and still exit zero.
    if printf '%s\n' "$result" | grep -q 'create topic .* success'; then break; fi
    attempt=$((attempt + 1))
    if [ "$attempt" -ge 30 ]; then
      printf 'Topic initialization failed for %s after bounded retries\n' "$topic" >&2
      exit 1
    fi
    sleep 1
  done
  printf 'Initialized topic %s (%s)\n' "$topic" "$kind"
done < "$topics"
