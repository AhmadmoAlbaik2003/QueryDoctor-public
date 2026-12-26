-- Running example, Listing 1.1 of the report.
SELECT id, total_amount, created_at
FROM orders
WHERE customer_id = 128
  AND status = 'PAID'
  AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
ORDER BY created_at DESC
LIMIT 20;
