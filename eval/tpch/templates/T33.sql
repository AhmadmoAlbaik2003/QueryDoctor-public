SELECT o_orderkey, o_custkey, o_totalprice
FROM orders
WHERE o_totalprice BETWEEN 0.00 AND 600000.00
ORDER BY o_totalprice
LIMIT 50;
