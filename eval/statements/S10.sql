SELECT id, total_amount, created_at
FROM orders
WHERE customer_id = 19999
  AND status = 'PAID'
  AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
ORDER BY created_at DESC
LIMIT 20;
