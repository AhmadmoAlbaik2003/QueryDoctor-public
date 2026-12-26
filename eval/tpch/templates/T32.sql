SELECT o_orderkey, o_custkey, o_totalprice
FROM orders
WHERE o_totalprice BETWEEN 100000.00 AND 150000.00
ORDER BY o_totalprice
LIMIT 50;
