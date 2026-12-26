SELECT id, total_amount, created_at
FROM orders
WHERE customer_id = 128
  AND status = 'PAID';
