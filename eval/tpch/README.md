# TPC-H: a second data model (Section 3.10.1)

TPC-H is a standard benchmark with eight tables of a trading company. Here it checks whether the results of RQ2 and RQ3
depend on our own test schema. The data has scale factor 1 (6,001,215 order lines) and comes from
[`io.trino.tpch`](https://github.com/trinodb/tpch), a Java port of the official generator. This is no official TPC-H run:
the numbers must not be compared with published TPC-H results.

| Folder | What |
|---|---|
| `official/` | The 22 queries of the specification with its validation parameters |
| `reduced/`, `reduced-large/` | H01 to H21: what is left of them in the supported subset |
| `templates/` | T01 to T36: the 12 templates of `../statements.tsv` with few, average and many rows |

## Rules, written before QueryDoctor saw any of these statements

**Database.** Primary keys only, no other index.

**Templates.** The same 12 forms. The tables are mapped as `orders` → `orders`, `order_items` → `lineitem`, `customers` →
`customer`; the columns as `customer_id` → `o_custkey`, `status` → `o_orderstatus`, `region` → `o_orderpriority`,
`total_amount` → `o_totalprice`, `created_at` → `o_orderdate`, `email` → `c_name`, `product_id` → `l_partkey`,
`quantity` → `l_quantity`. `values.sql` picks the customers and the pairs of priority and status by a fixed rule. The date ranges are one day, one
week and ten months. TPC-H data is spread evenly, so "many" orders of a customer are only 41.

**Reduced queries.** No official query is supported, because all have aggregates or subqueries. Of each query we keep

1. the tables of the outer `FROM`, or of the inner one when the outer one is a subquery;
2. joins with `=` between tables, and comparisons of a column with a constant, with the dates calculated;
3. as output the columns that the query puts out or calculates with;
4. `ORDER BY` and `LIMIT`, when every sort term is a plain column.

Added after the first run: every column of a join gets its table name in front. QueryDoctor refuses `o_custkey` without it,
also when only one table has such a column. The meaning is the same.

`LIKE`, `IN`, `OR`, subqueries and comparisons within one table are left out. Q13 (outer join), Q19 and Q22 (no condition
left) have no reduced version, so 19 remain. A reduced query returns more rows than the original one, and is not the original.

**Timing (RQ3).** 30 runs per state for the templates, as before, and 10 for the reduced queries, which take much longer.
H01, H07 and H09 return more than a million rows. They are analyzed but not timed, because reading the rows would hide
everything else.

## Results (26 December 2026, engine of version 0.1.1)

Files in `../results/2026-12-26-tpch/`. RQ1 was not repeated, because nobody has labelled these statements.

**Official queries.** All 22 are refused with a reason (`refusals.txt`): analytic queries are outside the supported subset.

**RQ2, share of the best possible gain that a search finds**

| | Templates (36) | Reduced queries (15 of 19 with a gain) |
|---|---|---|
| Beam search, default (β 4, 3 indexes tested) | 100% | **52%** |
| Beam search, β 4, 5 tested | 100% | 75% |
| Beam search, β 4, 10 tested | 100% | 92% |
| Single columns only | 91% | 60% |

With the default, 7 of the 15 reduced queries reach at least 95% and 7 less than 5%. The reason is the shortlist: it ranks an index by how
its columns fit and ignores the size of the table. For H21 the three tests go to `nation` (25 rows, twice) and to a useless index on `orders`, while
`lineitem (l_suppkey, l_orderkey)` with an estimated gain of 66% is never tested.

**RQ3, predicted against measured**

| | Templates | Reduced queries |
|---|---|---|
| Indexes measured | 67 | 11 |
| Direction agrees | 62 (93%) | 7 (64%) |
| Spearman | 0.91 | 0.33 |
| Slower with the index, all clearly | 5 | 4 |
| First suggestion faster | 35 of 36 | 6 of 8 |

Eight of the 16 timed reduced queries got no suggestion; for six of them the full search knows an index with a gain above 2%. All nine slowdowns had
a predicted gain between 22% and 69%. All 47 indexes with a predicted gain above 70% made the query faster. In the worst case, H14, the
query took twice as long (320 to 693 ms) for a predicted gain of 25%. The planner's estimate with the real index was just as wrong, so
this is an error of the cost model with default settings, not of HypoPG.

**Conclusion for version 0.1.1.** For queries on one table and simple joins the results do not depend on our schema. For joins of several tables of
very different size, the default search is not good enough.

## After the fix in version 0.1.2 (26 December 2026)

The shortlist now takes turns between the tables, the largest first, because an index can save at most the reading of its own
table. The rule has no new constant and changes nothing for a query on one table. **It was made after seeing the results above, so the
numbers below are not an independent test.** Files in `../results/2026-12-26-v0.1.2/`.

| | Before | After |
|---|---|---|
| Reduced queries, share of the best gain, default | 52% | 78% |
| Reduced queries, 5 tested | 75% | 83% |
| Reduced queries, 10 tested | 92% | 95% |
| Reduced queries that reach 95%, default | 7 of 15 | 11 of 15 |
| Templates, our 44 statements, wide statements | 100%, 100%, 99% | the same |
| Reduced queries: indexes measured, direction agrees | 11, 7 (64%) | 17, 12 (71%) |
| Reduced queries: Spearman | 0.33 | 0.63 |
| Reduced queries: first suggestion faster | 6 of 8 | 9 of 11 |
| Reduced queries: clearly slower indexes | 4 | 5 |
| Templates: direction agrees, Spearman | 62 of 67, 0.91 | the same |
| Our 44 statements: direction agrees, Spearman | 48 of 51, 0.76 | 47 of 51, 0.75, same indexes |

H17 now gets `lineitem (l_partkey)` and falls from 248 to 29 ms, H21 from 398 to 232 ms. Still open: H06, H10 and H12 get no suggestion
although the full search knows a gain of 8%, 17% and 33%. The search was not adjusted further, because that would fit it to
these queries. The report now says when possible indexes were not tested. The slowdowns come from the cost model and remain.

## Repeat it

From the project folder, after `mvn package`, with the test server running:

```powershell
docker exec querydoctor-db psql -U postgres -c "CREATE DATABASE qd_tpch OWNER qd_bench" -c "COMMENT ON DATABASE qd_tpch IS 'querydoctor-benchmark:tpch'"
docker exec querydoctor-db psql -U postgres -d qd_tpch -c "CREATE EXTENSION hypopg"
Get-Content eval/tpch/schema.sql | docker exec -i querydoctor-db psql -q -U qd_bench -d qd_tpch
$env:QUERYDOCTOR_PASSWORD = "dev-bench"
java -jar eval/target/querydoctor-eval.jar tpch-load --port 5433 --database qd_tpch --user qd_bench
docker exec querydoctor-db psql -U qd_bench -d qd_tpch -c "GRANT SELECT ON region, nation, supplier, customer, part, partsupp, orders, lineitem TO qd_reader"
```

Then run `rq2` and `rq3` as in [`../README.md`](../README.md) with `--database qd_tpch`, `--benchmark tpch` and the folders above.
