SELECT o_orderkey, o_custkey, o_totalprice
FROM orders
WHERE o_totalprice BETWEEN 150000.00 AND 150100.00
ORDER BY o_totalprice
LIMIT 50;
