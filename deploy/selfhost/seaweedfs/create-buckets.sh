#!/bin/sh
# Creates the object storage buckets the services use when they are missing.
# Access rules come from the identities in .secrets/s3.json (anonymous read on avatars only).
set -eu
shell() { echo "$1" | weed shell -master=seaweedfs:9333 -filer=seaweedfs:8888 2>/dev/null; }
buckets() { shell s3.bucket.list | sed -n 's/^[> ]*\([a-z0-9.-]*\)[[:space:]]size:.*/\1/p'; }
for bucket in attachments avatars; do
  if ! buckets | grep -qx "$bucket"; then shell "s3.bucket.create -name $bucket" >/dev/null; fi
  buckets | grep -qx "$bucket" || { echo "Cannot create bucket $bucket" >&2; exit 1; }
  echo "Bucket $bucket is ready"
done
