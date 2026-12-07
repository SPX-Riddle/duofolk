#!/bin/sh
set -eu
: "${ROCKETMQ_NAMESRV_ADDR:?ROCKETMQ_NAMESRV_ADDR must be set}"
: "${JAVA_HOME:?JAVA_HOME must be set}"
: "${ROCKETMQ_HOME:?ROCKETMQ_HOME must be set}"
admin() {
  # tools.sh fixes a 1 GiB heap and ignores JAVA_OPT_EXT; invoke the same CLI with bounded memory.
  "$JAVA_HOME/bin/java" -Xms32m -Xmx96m -XX:MaxMetaspaceSize=64m \
    "-Drmq.logback.configurationFile=$ROCKETMQ_HOME/conf/rmq.tools.logback.xml" \
    -cp "$ROCKETMQ_HOME/conf:$ROCKETMQ_HOME/lib/*" \
    org.apache.rocketmq.tools.command.MQAdminStartup "$@"
}
topics=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)/topics.tsv
while read -r topic kind; do
  case "$topic" in ''|'#'*) continue;; esac
  attempt=0
  while :; do
    if result=$(admin updateTopic -n "$ROCKETMQ_NAMESRV_ADDR" -c DefaultCluster -t "$topic" -a "+message.type=$kind" 2>&1); then
      status=0
    else
      status=$?
    fi
    # mqadmin may report an exception or an empty cluster and still exit zero.
    if [ "$status" -eq 0 ] && printf '%s\n' "$result" | grep -q 'create topic .* success'; then break; fi
    attempt=$((attempt + 1))
    if [ "$attempt" -ge 30 ]; then
      printf 'Topic initialization failed for %s after bounded retries\n' "$topic" >&2
      printf '%s\n' "$result" | sed 's/[[:xdigit:]]\{64\}/[REDACTED]/g' >&2
      exit 1
    fi
    sleep 1
  done
  printf 'Initialized topic %s (%s)\n' "$topic" "$kind"
done < "$topics"
