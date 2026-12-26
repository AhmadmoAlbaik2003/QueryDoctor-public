-- Run once in qd_eval as its owner qd_bench, see README.md.
-- A few secondary indexes, as a real database would have, so that some statements are already
-- well served and the plans also contain index, bitmap and nested loop steps.
\set ON_ERROR_STOP on
CREATE INDEX IF NOT EXISTS orders_created_at_idx ON orders (created_at);
CREATE INDEX IF NOT EXISTS orders_region_idx ON orders (region);
CREATE INDEX IF NOT EXISTS order_items_order_id_idx ON order_items (order_id);
GRANT SELECT ON customers, products, orders, order_items TO qd_reader;
VACUUM (ANALYZE);
