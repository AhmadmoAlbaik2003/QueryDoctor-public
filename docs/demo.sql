-- 1. The running example: one customer's newest paid orders.
SELECT id, total_amount, created_at
FROM orders
WHERE customer_id = 128
  AND status = 'PAID'
  AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
ORDER BY created_at DESC
LIMIT 20;

-- 2. The same query with placeholders, as an application sends it.
SELECT id, total_amount, created_at
FROM orders
WHERE customer_id = $1
  AND status = $2
ORDER BY created_at DESC
LIMIT 20;

-- 3. Not a query: QueryDoctor refuses it and says why.
DELETE FROM orders WHERE status = 'CANCELLED';
