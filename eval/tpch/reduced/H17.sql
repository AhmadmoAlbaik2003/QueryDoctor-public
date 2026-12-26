SELECT lineitem.l_extendedprice
FROM lineitem, part
WHERE part.p_partkey = lineitem.l_partkey
  AND part.p_brand = 'Brand#23'
  AND part.p_container = 'MED BOX';
