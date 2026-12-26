SELECT id, customer_id, total_amount
FROM orders
WHERE region = 'north'
  AND status = 'PAID'
  AND customer_id < 5000
  AND total_amount BETWEEN 10.00 AND 100.00
  AND created_at >= TIMESTAMPTZ '2025-06-01 00:00:00+00'
ORDER BY total_amount DESC
LIMIT 20;
