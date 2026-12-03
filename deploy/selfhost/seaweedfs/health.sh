#!/bin/sh
set -eu
# The master starts before volume recovery, the filer and the S3 listener.
# Checking it alone can publish a false-ready state during a restart.
wget -q -O /dev/null http://127.0.0.1:9333/cluster/status
wget -q -O /dev/null http://127.0.0.1:8888/
nc -z 127.0.0.1 8333
