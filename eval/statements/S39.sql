SELECT id, total_amount
FROM orders
WHERE created_at >= TIMESTAMPTZ '2026-06-01 00:00:00+00'
ORDER BY created_at
LIMIT 20;
