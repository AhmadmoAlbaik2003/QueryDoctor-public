SELECT o_orderkey, o_totalprice, o_orderdate
FROM orders
WHERE o_custkey = 1910
  AND o_orderstatus = 'F'
  AND o_orderdate >= DATE '1994-01-01'
ORDER BY o_orderdate DESC
LIMIT 20;
