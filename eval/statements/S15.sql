SELECT id, customer_id, total_amount
FROM orders
WHERE created_at >= TIMESTAMPTZ '2025-03-01 00:00:00+00'
  AND created_at < TIMESTAMPTZ '2026-01-01 00:00:00+00';
