SELECT o_orderkey, o_custkey, o_totalprice
FROM orders
WHERE o_orderdate >= DATE '1995-04-01'
  AND o_orderdate < DATE '1996-02-01';
