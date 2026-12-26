#!/bin/bash
# Creates the benchmark databases (FR-10) and their owner, the role qd_bench. The engine builds
# real indexes only in a database that the connecting role owns and that carries the comment
# 'querydoctor-benchmark:ID'. Runs at first start; on an existing volume see README.md.
set -euo pipefail
if [ -z "${QD_BENCH_PASSWORD:-}" ]; then
  echo "QD_BENCH_PASSWORD is not set, so no benchmark database is created." >&2
  exit 0
fi
run() { psql -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" "$@"; }

run -v pw="$QD_BENCH_PASSWORD" <<'SQL'
SELECT 'CREATE ROLE qd_bench LOGIN' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'qd_bench') \gexec
ALTER ROLE qd_bench PASSWORD :'pw';
SQL

for spec in ${QD_BENCH_DATABASES:-qd_bench:1000000}; do
  db=${spec%%:*}
  run -c "CREATE DATABASE $db OWNER qd_bench"
  run -d "$db" -f /querydoctor/schema.sql
  run -d "$db" -v orders="${spec##*:}" -f /querydoctor/seed.sql
  run -d "$db" -c "CREATE EXTENSION hypopg"
  # CREATE INDEX needs the owner of the table; owned sequences move with their tables.
  run -d "$db" <<'SQL'
DO $$
DECLARE t text;
BEGIN
  FOR t IN SELECT quote_ident(tablename) FROM pg_tables WHERE schemaname = 'public' LOOP
    EXECUTE 'ALTER TABLE ' || t || ' OWNER TO qd_bench';
  END LOOP;
END $$;
SQL
  run -c "COMMENT ON DATABASE $db IS 'querydoctor-benchmark:${QD_BENCH_ID:-local}'"
done
