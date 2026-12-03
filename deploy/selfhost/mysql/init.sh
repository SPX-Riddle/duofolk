#!/bin/sh
# Runs once, when MySQL starts with an empty data volume (/docker-entrypoint-initdb.d).
# Creates one database per service and applies server/sql/<service>.sql; services use the root account.
set -eu
sql_dir=/opt/duofolk/sql
for service in user chat admin; do
  MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket -uroot \
    -e "CREATE DATABASE IF NOT EXISTS duofolk_$service CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci"
  MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket -uroot "duofolk_$service" < "$sql_dir/$service.sql"
  echo "Initialized database duofolk_$service"
done
