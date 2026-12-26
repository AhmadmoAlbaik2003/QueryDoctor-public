SELECT id, customer_id, total_amount
FROM orders
WHERE total_amount BETWEEN 499.90 AND 500.00
ORDER BY total_amount
LIMIT 50;
