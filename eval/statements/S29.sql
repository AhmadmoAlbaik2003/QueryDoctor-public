SELECT id, order_id, unit_price
FROM order_items
WHERE product_id = 42
  AND quantity >= 3;
