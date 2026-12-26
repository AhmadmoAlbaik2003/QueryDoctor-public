SELECT id, customer_id
FROM orders
WHERE status = 'PENDING'
  AND created_at >= TIMESTAMPTZ '2026-03-01 00:00:00+00'
  AND created_at < TIMESTAMPTZ '2026-03-01 01:00:00+00';
