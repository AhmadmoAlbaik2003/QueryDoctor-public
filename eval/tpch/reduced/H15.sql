SELECT supplier.s_suppkey, supplier.s_name, supplier.s_address, supplier.s_phone, lineitem.l_extendedprice, lineitem.l_discount
FROM supplier, lineitem
WHERE supplier.s_suppkey = lineitem.l_suppkey
  AND lineitem.l_shipdate >= DATE '1996-01-01'
  AND lineitem.l_shipdate < DATE '1996-04-01'
ORDER BY supplier.s_suppkey;
