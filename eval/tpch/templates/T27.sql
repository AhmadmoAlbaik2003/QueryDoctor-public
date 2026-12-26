SELECT l.l_orderkey, l.l_partkey, l.l_quantity
FROM orders o
JOIN lineitem l ON l.l_orderkey = o.o_orderkey
WHERE o.o_orderdate >= DATE '1995-04-01'
  AND o.o_orderdate < DATE '1996-02-01';
