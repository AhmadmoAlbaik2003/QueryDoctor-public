SELECT id, total_amount, created_at
FROM orders
WHERE customer_id = 3850
  AND status = 'PAID';
