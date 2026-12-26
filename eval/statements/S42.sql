SELECT o.id, p.name
FROM orders o, products p
WHERE o.customer_id = 19999
  AND p.category = 'books';
