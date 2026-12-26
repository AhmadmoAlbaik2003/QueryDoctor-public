SELECT o_orderkey, o_totalprice, o_orderdate
FROM orders
WHERE o_custkey = 1910
  AND o_orderstatus = 'F';
