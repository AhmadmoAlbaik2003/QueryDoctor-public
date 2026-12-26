SELECT id, customer_id
FROM orders
WHERE status = 'PAID'
LIMIT 10;
