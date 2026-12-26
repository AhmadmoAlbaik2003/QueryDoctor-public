SELECT o_orderkey, o_totalprice
FROM orders
WHERE o_orderpriority = '2-HIGH' AND o_orderstatus = 'F';
