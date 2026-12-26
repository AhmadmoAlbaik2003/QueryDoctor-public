SELECT o.id, o.total_amount, o.created_at
FROM customers c
JOIN orders o ON o.customer_id = c.id
WHERE c.email = 'customer3850@example.com';
