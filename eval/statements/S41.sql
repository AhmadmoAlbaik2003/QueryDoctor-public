SELECT id, total_amount
FROM orders
WHERE customer_id = 3850
  AND status <> 'PAID';
