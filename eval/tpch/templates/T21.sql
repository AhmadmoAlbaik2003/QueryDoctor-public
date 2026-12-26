SELECT o_orderkey, o_totalprice
FROM orders
WHERE o_orderpriority = '5-LOW' AND o_orderstatus = 'O';
