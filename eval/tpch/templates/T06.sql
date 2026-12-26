SELECT o_orderkey, o_totalprice, o_orderdate
FROM orders
WHERE o_custkey = 3451
  AND o_orderstatus = 'F';
