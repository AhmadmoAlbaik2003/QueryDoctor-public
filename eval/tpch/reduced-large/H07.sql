SELECT n1.n_name, n2.n_name, lineitem.l_shipdate, lineitem.l_extendedprice, lineitem.l_discount
FROM supplier, lineitem, orders, customer, nation n1, nation n2
WHERE supplier.s_suppkey = lineitem.l_suppkey
  AND orders.o_orderkey = lineitem.l_orderkey
  AND customer.c_custkey = orders.o_custkey
  AND supplier.s_nationkey = n1.n_nationkey
  AND customer.c_nationkey = n2.n_nationkey
  AND lineitem.l_shipdate BETWEEN DATE '1995-01-01' AND DATE '1996-12-31';
