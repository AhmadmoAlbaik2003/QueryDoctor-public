SELECT id, customer_id, total_amount
FROM orders
WHERE total_amount BETWEEN 100.00 AND 150.00
ORDER BY total_amount
LIMIT 50;
