SELECT supplier.s_name
FROM supplier, lineitem l1, orders, nation
WHERE supplier.s_suppkey = l1.l_suppkey
  AND orders.o_orderkey = l1.l_orderkey
  AND orders.o_orderstatus = 'F'
  AND supplier.s_nationkey = nation.n_nationkey
  AND nation.n_name = 'SAUDI ARABIA';
