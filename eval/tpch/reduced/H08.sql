SELECT orders.o_orderdate, lineitem.l_extendedprice, lineitem.l_discount, n2.n_name
FROM part, supplier, lineitem, orders, customer, nation n1, nation n2, region
WHERE part.p_partkey = lineitem.l_partkey
  AND supplier.s_suppkey = lineitem.l_suppkey
  AND lineitem.l_orderkey = orders.o_orderkey
  AND orders.o_custkey = customer.c_custkey
  AND customer.c_nationkey = n1.n_nationkey
  AND n1.n_regionkey = region.r_regionkey
  AND region.r_name = 'AMERICA'
  AND supplier.s_nationkey = n2.n_nationkey
  AND orders.o_orderdate BETWEEN DATE '1995-01-01' AND DATE '1996-12-31'
  AND part.p_type = 'ECONOMY ANODIZED STEEL';
