SELECT part.p_brand, part.p_type, part.p_size, partsupp.ps_suppkey
FROM partsupp, part
WHERE part.p_partkey = partsupp.ps_partkey
  AND part.p_brand <> 'Brand#45';
