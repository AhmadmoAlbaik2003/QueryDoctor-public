SELECT partsupp.ps_partkey, partsupp.ps_supplycost, partsupp.ps_availqty
FROM partsupp, supplier, nation
WHERE partsupp.ps_suppkey = supplier.s_suppkey
  AND supplier.s_nationkey = nation.n_nationkey
  AND nation.n_name = 'GERMANY';
