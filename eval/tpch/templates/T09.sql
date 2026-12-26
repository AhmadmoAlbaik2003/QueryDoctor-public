SELECT o_orderkey, o_orderstatus, o_orderdate
FROM orders
WHERE o_custkey = 3451
ORDER BY o_orderdate DESC
LIMIT 20;
