SELECT l_orderkey, l_linenumber, l_extendedprice
FROM lineitem
WHERE l_partkey = 49981
  AND l_quantity >= 45;
