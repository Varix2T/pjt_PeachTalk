#!/bin/sh
set -eu

psql -X --quiet --set=ON_ERROR_STOP=1 \
  --username "$POSTGRES_USER" \
  --dbname "$POSTGRES_DB" \
  --file /run/secrets/db_bootstrap_sql
