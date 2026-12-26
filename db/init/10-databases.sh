#!/bin/bash
# Runs once, when the data volume is empty.
#   qd_small  100,000 orders, HypoPG      qd_large  1,000,000 orders, HypoPG
#   qd_plain  100,000 orders, no HypoPG (tests the E1 fallback)
set -euo pipefail
run() { psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" "$@"; }

run -v pw="$QD_READER_PASSWORD" <<'SQL'
CREATE ROLE qd_reader LOGIN PASSWORD :'pw';
ALTER ROLE qd_reader SET default_transaction_read_only = on;
SQL

# QD_DATABASES can name a smaller set, which the integration tests use.
for spec in ${QD_DATABASES:-qd_small:100000 qd_large:1000000 qd_plain:100000}; do
  db=${spec%%:*}
  run -c "CREATE DATABASE $db"
  run -d "$db" -f /querydoctor/schema.sql
  run -d "$db" -v orders="${spec##*:}" -f /querydoctor/seed.sql
  run -d "$db" -c "GRANT SELECT ON ALL TABLES IN SCHEMA public TO qd_reader"
  if [ "$db" != qd_plain ]; then run -d "$db" -c "CREATE EXTENSION hypopg"; fi
done

# Benchmark databases, owned by qd_bench (FR-10).
bash /querydoctor/create-benchmark.sh
