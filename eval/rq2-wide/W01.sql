SELECT id, total_amount, created_at
FROM orders
WHERE customer_id = 3850
  AND region = 'north'
  AND status = 'PAID'
  AND total_amount >= 100
  AND created_at >= TIMESTAMPTZ '2025-06-01 00:00:00+00'
ORDER BY created_at DESC
LIMIT 20;
