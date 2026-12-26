SELECT o.id, c.full_name, o.total_amount
FROM orders o
JOIN customers c ON c.id = o.customer_id
WHERE o.region = 'north'
  AND o.status = 'CANCELLED'
ORDER BY o.total_amount DESC
LIMIT 10;
