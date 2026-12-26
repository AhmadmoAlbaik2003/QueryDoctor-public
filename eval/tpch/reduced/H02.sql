SELECT supplier.s_acctbal, supplier.s_name, nation.n_name, part.p_partkey, part.p_mfgr, supplier.s_address, supplier.s_phone, supplier.s_comment
FROM part, supplier, partsupp, nation, region
WHERE part.p_partkey = partsupp.ps_partkey
  AND supplier.s_suppkey = partsupp.ps_suppkey
  AND part.p_size = 15
  AND supplier.s_nationkey = nation.n_nationkey
  AND nation.n_regionkey = region.r_regionkey
  AND region.r_name = 'EUROPE'
ORDER BY supplier.s_acctbal DESC, nation.n_name, supplier.s_name, part.p_partkey
LIMIT 100;
