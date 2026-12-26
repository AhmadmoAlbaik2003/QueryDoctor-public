SELECT customer.c_name, customer.c_custkey, orders.o_orderkey, orders.o_orderdate, orders.o_totalprice, lineitem.l_quantity
FROM customer, orders, lineitem
WHERE customer.c_custkey = orders.o_custkey
  AND orders.o_orderkey = lineitem.l_orderkey
ORDER BY orders.o_totalprice DESC, orders.o_orderdate
LIMIT 100;
