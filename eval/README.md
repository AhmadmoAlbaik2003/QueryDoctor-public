# Evaluation (Section 3.10)

| Path | What |
|---|---|
| `statements/` | 44 supported statements for RQ1 to RQ3: 12 templates × few, average and many matching rows, plus 8 single statements |
| `statements.tsv` | Template, value class and features of each statement. Not for reviewers before labeling |
| `unsupported/`, `unsupported.tsv` | 12 statements that must be refused with a reason (FR-03) |
| `rq2-wide/` | 6 statements with 5 or 6 usable columns on one table, for RQ2 only, so the full search becomes expensive |
| [`tpch/`](tpch/README.md) | The TPC-H schema, its queries and the same templates on it, with the results |
| [`rivals/`](rivals/README.md) | The comparison with index_advisor and Dexter: rules, program and results |
| `LABELING.md`, `labels/` | Guide and blank sheet for reviewers, and the sheets of two AI models |
| `results/` | `2026-12-26` is the final run with version 0.1.0; `2026-12-20` is the run in the report; `2026-12-26-tpch` is TPC-H with version 0.1.1; `2026-12-26-v0.1.2` is everything again with version 0.1.2 |
| `reviewer-kit/`, `tryout-kit/` | What else goes into the two files for them |
| `setup.sql` | Extra indexes of the evaluation database |
| `src/`, `pom.xml` | The evaluation program. It uses the engine but is not part of it, so `querydoctor.jar` never contains it |

## Results of the final run

| | |
|---|---|
| RQ1, against the AI labels, measured plans | precision 1.00, recall 0.91; 31 of 34 problems found, none reported wrongly |
| RQ1, estimated plans | precision 1.00, recall 0.82 |
| RQ2 | the beam search keeps 99.99% of the best gain, with 3.8 to 4.8 planner calls instead of 8.9 |
| RQ3 | 47 of 51 predicted directions agree, Spearman 0.75, 2 slowdowns (version 0.1.2) |

Two earlier runs gave the same results for RQ1 and RQ2, and 49 and 48 of 51 for RQ3.

These numbers are for our own schema. On [TPC-H](tpch/README.md) the templates give similar results, but on joins of
many tables the default beam search keeps only 52% of the best gain, and 78% since version 0.1.2. That fix changes no RQ1 or RQ2 result on our
schema.

## Evaluation database

`qd_eval` has the data of `qd_large` (1,000,000 orders) plus the indexes of `setup.sql`. It is a
benchmark database (ID `eval`, owner `qd_bench`), so RQ3 can build real indexes in it. From the
project folder, with the test server running:

```powershell
docker exec -e QD_BENCH_DATABASES=qd_eval:1000000 -e QD_BENCH_ID=eval querydoctor-db bash /querydoctor/create-benchmark.sh
Get-Content eval/setup.sql | docker exec -i querydoctor-db psql -q -U qd_bench -d qd_eval
```

The rule thresholds in `PlanRules` (selective = at most 10% of a table of at least 10,000 rows;
sort = at least 10 × LIMIT and 1,000 rows; estimate gap = factor 5 and 100 rows; 1,000 nested
loop lookups) were fixed before the evaluation and are not tuned on these statements. The
reviewers get the same values in `LABELING.md`.

The statements were written before any rule output was looked at. The check that each one runs
read only the report status (44 COMPLETED, 12 UNSUPPORTED).

## RQ1: diagnostic accuracy

Build the engine and the evaluation program with `mvn package`, then from the project folder. Collecting runs
every rule on each statement twice: on the estimated plan, as in normal use, and on a measured
plan from `EXPLAIN (ANALYZE)`, which runs the statement. `RowEstimateGap` and the measured loop
count of `NestedLoopManyLookups` need the second one.

```powershell
$env:QUERYDOCTOR_PASSWORD = "dev-reader"
java -jar eval/target/querydoctor-eval.jar rq1-collect --statements eval/statements --port 5433 --database qd_eval --user qd_reader --out eval/results/rq1-findings.csv
```

The reviewers get `dist/reviewer-kit.zip`, made by `scripts/reviewer-kit.ps1`. It has its own database and no
results. `dist/tryout-kit.zip` with QueryDoctor itself is only for after the labels (NFR-06, see
[usability-review.md](../docs/usability-review.md)). The messages are in
[reviewer-invitation.md](../docs/reviewer-invitation.md).

When both sheets are in, put them into `eval/labels/`:

```powershell
java -jar eval/target/querydoctor-eval.jar rq1-score --findings eval/results/rq1-findings.csv --labels eval/labels/reviewer-a.csv eval/labels/reviewer-b.csv --out eval/results
```

This writes `rq1-agreement.csv` (Cohen's kappa per problem and over all cells). If the sheets
differ, it lists the cells in `rq1-disagreements.csv` and stops. The reviewers settle them in a
third sheet, which goes in with `--agreed eval/labels/agreed.csv`. Then it writes `rq1-scores.csv`
(TP, FP, FN, TN, precision, recall, F1 per rule and in all, for both plan modes) and
`rq1-silence.csv` (problem-free statements with no finding). A share without a denominator, such
as the precision of a rule that never fired, is left empty.

No person has labelled the statements so far. The published scores use a sheet by an AI model, Claude Opus 5.6.
A second one by Claude Sonnet 5.6 agrees in every cell (kappa 1.00), which does not replace two people
([how they were made](labels/reviewer-ai.md)). To score a single sheet, give only that file after `--labels`.
People who label later must not look at `labels/reviewer-ai*.csv` or `results/` first.

## RQ2: search efficiency

```powershell
java -jar eval/target/querydoctor-eval.jar rq2 --statements eval/statements --port 5433 --database qd_eval --user qd_reader --out eval/results
```

For each statement, in one session so that every method sees the same statistics and settings:
the full search (every ordered key of up to 4 usable columns, Equation 2.4 extended by one width, because the beam's required pattern can reach 4 columns), single-column keys,
and the beam search for β 2, 4, 8 and P 3, 5, 10. Each candidate is tested alone with HypoPG.
Keys that an existing index already serves are left out of the references, as the pruner does,
because a hypothetical copy of an existing index can look cheaper than the real index.

`rq2-results.csv` has one line per statement and method: candidates tested, planner calls,
candidates cut by the beam (`search_limit_dropped`) or the budget (`budget_dropped`), best cost
reduction and its index, share of the full search's best, and generation and test time.
`rq2-summary.csv` averages each method and setting. Shares count only statements where the full
search found a gain above ε (2%); a beam search that finds nothing there scores 0.

The 44 statements have at most 4 usable columns per table, so there the full search stays cheap.
Run the same command on `eval/rq2-wide` with `--out eval/results/rq2-wide` to see the trade-off
where the full search needs hundreds of planner calls.

## RQ3: predicted versus measured

```powershell
$env:QUERYDOCTOR_PASSWORD = "dev-bench"
java -jar eval/target/querydoctor-eval.jar rq3 --statements eval/statements --port 5433 --database qd_eval --user qd_bench --benchmark eval --out eval/results
```

For each statement, the engine analyzes it on `qd_eval` and builds every recommended index there
as a real index, one at a time. It runs the statement 3 times untimed and 30 times timed in each
state, alternating which state goes first, then drops the index (see `engine/PROTOCOL.md`,
`benchmark/run`). It prints one line per statement as it goes.

`rq3-results.csv` has one line per index: HypoPG's predicted cost reduction, the planner's cost
reduction with the real index, the measured reduction of the median time, medians and
interquartile ranges, whether the plan used the index, whether predicted and measured directions
agree (a change within ε = 2% counts as none), and whether it got slower (by more than ε) or
clearly slower (also with no overlap of the middle halves). `rq3-summary.csv` has the share of
agreeing directions, Spearman's rank correlation of predicted and measured reductions, and the
number of slowdowns.
