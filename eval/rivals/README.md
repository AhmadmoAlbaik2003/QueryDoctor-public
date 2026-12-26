# Comparison with index_advisor and Dexter

Two free tools also suggest PostgreSQL indexes with HypoPG. This compares their advice with QueryDoctor's.

| Tool | Version | How it searches |
|---|---|---|
| [index_advisor](https://github.com/supabase/index_advisor) | 0.2.1 | Creates a hypothetical index on every single column of the database at once and returns those that the planner uses |
| [Dexter](https://github.com/ankane/dexter) | 0.6.3 | Tries all single columns of the query and all pairs of them, and suggests an index only when it halves the cost |
| QueryDoctor | 0.1.3 | Beam search over the conditions and the order, up to 3 candidates tested one at a time |

## Rules, written before any of the tools was run for this comparison (26 December 2026)

**Same conditions.** The same databases, statistics, planner settings and database user for all. Every tool runs with its default
settings, on one statement at a time. Nothing in QueryDoctor is changed because of the results.

**What counts as the advice.** What a user would build who follows the tool:

- index_advisor and Dexter: all indexes of the answer together, because that is how they are meant.
- QueryDoctor: only the first suggestion, because its suggestions are alternatives, each tested alone.

**Statements.** Our 44 (`../statements`), the 6 wide ones (`../rq2-wide`), and from TPC-H the 36 templates, the 16 reduced
queries, the 3 large reduced queries and the 22 official queries. QueryDoctor was developed with our schema in view and its shortlist was
changed after the TPC-H results, so none of these sets is neutral. All but the official queries are
also limited to the SQL that QueryDoctor accepts, which favors it. The official queries are there to show the other side.

**Measures**

1. *Answered*: the tool accepts the statement and does not end with an error. "No index" is an answer.
2. *Estimated reduction*: the planner's cost with the advice as hypothetical indexes, against the cost without. Computed for all tools by the same
   code, not taken from their output. No advice counts as 0.
3. *Share of the best single index*: measure 2 divided by the best result of the full search of RQ2, for statements where that search
   gains more than 2%. A set of several indexes can exceed 1.
4. *Measured reduction*: the median time with the advice as real indexes, against the time without. No advice counts as 0. The states of all
   tools are timed in turn, in a rotating order, 30 runs each (10 for the reduced queries), after 3 untimed ones. Equal advice is timed once and counts for each tool.
   The large reduced queries and the official queries are not timed: the first return over a million rows, and some of the second
   would run very long without an index.
5. *Better, equal, worse*: QueryDoctor against each rival per statement, by median time. Equal means the same advice, or medians
   that differ by at most 10% or 0.1 ms.
6. *Price*: the number of indexes and their real size.
7. *Slower*: statements that the advice makes more than 2% slower, and those where also the middle halves of the times do not overlap.

All results are published, also where a rival is better.

## Results (26 December 2026)

Files in `../results/2026-12-26-rivals/`. The timing was done twice with the same advice; `repeat/` has the second run.

**Speed with real indexes: statements where QueryDoctor's advice is better, equal or worse**

| Statements | Against index_advisor | Against Dexter |
|---|---|---|
| Our 44 | 9 / 33 / 2 | 9 / 35 / 0 |
| 6 wide | 4 / 2 / 0 | 3 / 3 / 0 |
| 36 TPC-H templates | 9 / 24 / 3 | 5 / 31 / 0 |
| 16 reduced TPC-H queries | 5 / 9 / 2 | 5 / 9 / 2 |
| All 102 | **27 / 68 / 7** | **22 / 78 / 2** |

In the second run only H18 changed, from better to equal against both, by a difference of about 0.1 ms.

**All measures**

| | QueryDoctor | index_advisor | Dexter |
|---|---|---|---|
| Our 44: estimated reduction, mean | 56% | 54% | 51% |
| Our 44: measured reduction, mean / median | 53% / 88% | 5% / 66% | 1% / 6% |
| Wide: estimated / measured, mean | 88% / 96% | 64% / 73% | 80% / 80% |
| Templates: estimated / measured, mean | 84% / 83% | 85% / 82% | 78% / 79% |
| Reduced: estimated / measured, mean | 36% / 22% | 36% / −8% | 26% / 3% |
| Statements made clearly slower, of 102 | 2 | 5 | 2 |
| Statements with advice, of 102 | 81 | 82 | 63 |
| Indexes / their size, all 102 | 81 / 3.3 GB | 101 / 2.0 GB | 63 / 1.5 GB |
| 22 official queries: answered / with advice | **0 / 0** | 22 / 19 | 22 / 7 |
| 22 official queries: estimated reduction, mean | 0% | 38% | 26% |

The means of the 44 statements depend on one statement. For S34 both rivals suggest `orders (total_amount)`, and the query
goes from 21 to 429 ms, a "reduction" of about −1,970%. The median is not affected.

**What is behind the numbers**

- *QueryDoctor is better* where an index needs several columns in the right order: a filter with a `LIMIT` (S34 to S36), two filters on one table
  (S18 to S20), a filter and a range (S28, W04). index_advisor has only single columns. Dexter has pairs, but keeps silent below a gain of 50%.
- *index_advisor is better* where a join needs an index on both tables (S22, S23, T22 to T24: 1 instead of 2 or 10 ms). QueryDoctor
  tests every index alone, so it cannot see that two help each other. It also finds something for H02 and H10, where QueryDoctor says nothing.
- *Dexter is better* where silence is right: H05 and H14, where QueryDoctor's index makes the query slower.
- *QueryDoctor's indexes are larger*, often without being faster. For S10, S11 and T04 to T12 a single column does the same with less
  than half of the size.
- *SQL*: QueryDoctor refuses every official TPC-H query. The rivals read them all, because they leave the reading to PostgreSQL or its own parser.
- All three trust the planner. The slowdowns H05, H14, H21, H04 and S34 are errors of its cost model that no hypothetical index shows.

**Conclusion.** Within the SQL that QueryDoctor accepts, its first suggestion is at least as fast as the advice of index_advisor for 95 of 102 statements
and of Dexter for 100. For general use the rivals are ahead, because they accept much more SQL. The next steps that would help most are more SQL,
testing indexes together for joins, and preferring the smaller of two equally good indexes.

**Checks.** For 122 of the 124 statements that index_advisor answered here, its own estimated reduction agrees with ours within one percentage point; H08 and
Q08 differ by 2.5. No index was left behind.

**Limits.** The statements favor QueryDoctor (see the rules). One computer, two schemas, one statement at a time; both rivals are also made for whole
workloads, which was not tested. The cost of the extra indexes for writes was not measured, only their size. QueryDoctor's later suggestions,
which a user might also build, do not count here; one of them for S34 made the query slower in RQ3.

## Repeat it

With the test server and the databases `qd_eval` and `qd_tpch` ready, from the project folder (about 15 minutes):

```powershell
mvn package
docker build -t querydoctor-rivals eval/rivals
$env:QUERYDOCTOR_PASSWORD = "dev-bench"
powershell -ExecutionPolicy Bypass -File eval/rivals/run.ps1
```
