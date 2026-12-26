SELECT o.o_orderkey, c.c_name, o.o_totalprice
FROM orders o
JOIN customer c ON c.c_custkey = o.o_custkey
WHERE o.o_orderpriority = '1-URGENT'
  AND o.o_orderstatus = 'P'
ORDER BY o.o_totalprice DESC
LIMIT 10;
