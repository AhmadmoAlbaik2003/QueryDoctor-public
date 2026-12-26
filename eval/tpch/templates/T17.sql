SELECT o_orderkey, o_custkey
FROM orders
WHERE o_orderstatus = 'P'
  AND o_orderdate >= DATE '1995-04-01'
  AND o_orderdate < DATE '1995-04-08';
