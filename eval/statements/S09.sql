SELECT id, status, created_at
FROM orders
WHERE customer_id = 128
ORDER BY created_at DESC
LIMIT 20;
