SELECT part.p_type, lineitem.l_extendedprice, lineitem.l_discount
FROM lineitem, part
WHERE lineitem.l_partkey = part.p_partkey
  AND lineitem.l_shipdate >= DATE '1995-09-01'
  AND lineitem.l_shipdate < DATE '1995-10-01';
