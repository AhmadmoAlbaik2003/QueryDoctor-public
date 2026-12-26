SELECT customer.c_custkey, customer.c_name, lineitem.l_extendedprice, lineitem.l_discount, customer.c_acctbal, nation.n_name, customer.c_address, customer.c_phone, customer.c_comment
FROM customer, orders, lineitem, nation
WHERE customer.c_custkey = orders.o_custkey
  AND lineitem.l_orderkey = orders.o_orderkey
  AND orders.o_orderdate >= DATE '1993-10-01'
  AND orders.o_orderdate < DATE '1994-01-01'
  AND lineitem.l_returnflag = 'R'
  AND customer.c_nationkey = nation.n_nationkey;
