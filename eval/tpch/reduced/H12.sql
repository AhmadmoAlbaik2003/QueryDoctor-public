SELECT lineitem.l_shipmode, orders.o_orderpriority
FROM orders, lineitem
WHERE orders.o_orderkey = lineitem.l_orderkey
  AND lineitem.l_receiptdate >= DATE '1994-01-01'
  AND lineitem.l_receiptdate < DATE '1995-01-01'
ORDER BY lineitem.l_shipmode;
