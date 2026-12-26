SELECT o_orderkey, o_orderstatus, o_orderdate
FROM orders
WHERE o_custkey = 1910
ORDER BY o_orderdate DESC
LIMIT 20;
