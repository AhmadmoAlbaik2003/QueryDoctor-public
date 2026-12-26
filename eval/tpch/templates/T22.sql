SELECT o.o_orderkey, o.o_totalprice, o.o_orderdate
FROM customer c
JOIN orders o ON o.o_custkey = c.c_custkey
WHERE c.c_name = 'Customer#000001910';
