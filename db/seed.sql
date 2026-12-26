-- Repeatable test data. Usage: psql -v orders=100000 -f seed.sql (at least 6,400 orders,
-- because there is one customer per 50 orders and customer 128 must exist).
--  * Skew: a few customers place most orders (cube of a uniform random number).
--    Customer 128 of the running query is the biggest one, so its LIMIT 20 has
--    thousands of rows to sort. Customer 1 takes the place 128 would have had.
--  * Correlation: almost every order in region 'west' is PAID, so estimates that
--    treat region and status as independent are wrong (Section 2.4.2).
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL timezone = 'UTC';
SELECT setseed(0.42);

INSERT INTO customers
SELECT g, 'Customer ' || g, 'customer' || g || '@example.com',
       timestamptz '2024-01-01' + random() * interval '365 days'
FROM generate_series(1, :orders / 50) AS g;

INSERT INTO products
SELECT g, 'Product ' || g,
       (ARRAY['books','games','garden','kitchen','music','office','sport','toys'])[1 + g % 8],
       round((5 + random() * 195)::numeric, 2)
FROM generate_series(1, 1000) AS g;

-- Orders arrive over time: created_at grows with id, plus up to one day of noise.
WITH r AS MATERIALIZED (
    SELECT g, random() AS r_customer, random() AS r_region, random() AS r_status,
           random() AS r_amount, random() AS r_time
    FROM generate_series(1, :orders) AS g
), placed AS (
    SELECT *, 1 + floor((:orders / 50) * power(r_customer, 3))::bigint AS customer_rank,
              CASE WHEN r_region < 0.40 THEN 'north'
                   WHEN r_region < 0.70 THEN 'south'
                   WHEN r_region < 0.90 THEN 'east'
                   ELSE 'west' END AS region
    FROM r
)
INSERT INTO orders
SELECT g,
       CASE customer_rank WHEN 1 THEN 128 WHEN 128 THEN 1 ELSE customer_rank END,
       region,
       CASE WHEN region = 'west' THEN CASE WHEN r_status < 0.98 THEN 'PAID' ELSE 'PENDING' END
            WHEN r_status < 0.55 THEN 'PAID'
            WHEN r_status < 0.80 THEN 'SHIPPED'
            WHEN r_status < 0.90 THEN 'PENDING'
            WHEN r_status < 0.97 THEN 'CANCELLED'
            ELSE 'REFUNDED' END,
       round((10 + r_amount * 490)::numeric, 2),
       timestamptz '2025-01-01' + (g::float8 / :orders) * interval '700 days'
                                + r_time * interval '1 day'
FROM placed
ORDER BY g;

-- One to five items per order, three on average.
WITH r AS MATERIALIZED (
    SELECT o, random() AS r_product, random() AS r_quantity
    FROM generate_series(1, :orders) AS o, generate_series(1, 1 + o % 5) AS line
)
INSERT INTO order_items
SELECT row_number() OVER (ORDER BY r.o, r.r_product), r.o, p.id,
       1 + floor(r.r_quantity * 5)::int, p.price
FROM r JOIN products p ON p.id = 1 + floor(r.r_product * 1000)::bigint;
COMMIT;

VACUUM (ANALYZE) customers, products, orders, order_items;
