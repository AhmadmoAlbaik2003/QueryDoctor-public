SELECT id, total_amount, created_at
FROM orders
WHERE customer_id = 19999
  AND status = 'PAID';
