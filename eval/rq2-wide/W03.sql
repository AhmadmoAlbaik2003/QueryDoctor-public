SELECT id, order_id, quantity
FROM order_items
WHERE product_id = 42
  AND quantity >= 3
  AND unit_price > 50.00
  AND order_id > 500000
  AND id < 2500000
ORDER BY order_id DESC
LIMIT 10;
