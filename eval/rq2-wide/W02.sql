SELECT id, customer_id, total_amount
FROM orders
WHERE region = 'east'
  AND status = 'SHIPPED'
  AND customer_id >= 1000
  AND total_amount BETWEEN 200.00 AND 300.00
  AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
  AND id > 500000
ORDER BY total_amount
LIMIT 50;
