SELECT oi.order_id, oi.product_id, oi.quantity
FROM orders o
JOIN order_items oi ON oi.order_id = o.id
WHERE o.created_at >= TIMESTAMPTZ '2026-03-01 00:00:00+00'
  AND o.created_at < TIMESTAMPTZ '2026-03-01 01:00:00+00';
