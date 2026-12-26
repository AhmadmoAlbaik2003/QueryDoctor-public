SELECT id, total_amount
FROM orders
WHERE region = 'west' AND status = 'REFUNDED';
