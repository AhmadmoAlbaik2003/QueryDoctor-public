SELECT id, total_amount
FROM orders
WHERE region = 'north' AND status = 'SHIPPED';
