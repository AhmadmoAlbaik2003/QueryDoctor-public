SELECT id, status, created_at
FROM orders
WHERE customer_id = 19999
ORDER BY created_at DESC
LIMIT 20;
