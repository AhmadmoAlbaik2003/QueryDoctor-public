SELECT o_orderpriority
FROM orders
WHERE o_orderdate >= DATE '1993-07-01'
  AND o_orderdate < DATE '1993-10-01'
ORDER BY o_orderpriority;
