SELECT id, total_amount
FROM orders
WHERE customer_id = 19999
  AND region = 'south'
  AND status = 'PENDING'
  AND total_amount < 400.00
  AND created_at >= TIMESTAMPTZ '2025-03-01 00:00:00+00'
  AND id > 1000
ORDER BY created_at
LIMIT 5;
