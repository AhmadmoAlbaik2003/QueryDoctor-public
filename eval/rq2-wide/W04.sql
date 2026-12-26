SELECT o.id, oi.product_id, oi.quantity
FROM orders o
JOIN order_items oi ON oi.order_id = o.id
WHERE o.customer_id = 128
  AND o.region = 'west'
  AND o.status = 'PAID'
  AND o.created_at >= TIMESTAMPTZ '2026-06-01 00:00:00+00'
  AND oi.product_id = 42
  AND oi.quantity >= 2
  AND oi.unit_price < 100.00;
