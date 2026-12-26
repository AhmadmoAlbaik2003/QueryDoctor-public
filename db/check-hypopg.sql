-- M0 check: does a what-if trial work for the read-only role?
-- docker exec -i querydoctor-db psql -U qd_reader -d qd_small < db/check-hypopg.sql
\set ON_ERROR_STOP on
\set q 'SELECT id, total_amount, created_at FROM orders WHERE customer_id = 128 AND status = ''PAID'' AND created_at >= TIMESTAMPTZ ''2026-01-01 00:00:00+00'' ORDER BY created_at DESC LIMIT 20'
BEGIN READ ONLY;
SELECT extversion FROM pg_extension WHERE extname = 'hypopg';
SELECT hypopg_reset();
EXPLAIN :q;
SELECT indexname FROM hypopg_create_index('CREATE INDEX ON orders (customer_id, status, created_at DESC)');
EXPLAIN :q;
SELECT hypopg_reset();
ROLLBACK;
