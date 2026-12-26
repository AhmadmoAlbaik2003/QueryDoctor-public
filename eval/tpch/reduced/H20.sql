SELECT supplier.s_name, supplier.s_address
FROM supplier, nation
WHERE supplier.s_nationkey = nation.n_nationkey
  AND nation.n_name = 'CANADA'
ORDER BY supplier.s_name;
