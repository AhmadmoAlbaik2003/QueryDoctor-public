# Demo script

About ten minutes, in VS Code with the extension installed from the VSIX. The numbers below are
from the test database on 20 Dec 2026; costs are planner estimates and stay the same, times vary a
little.

## Before you start

- [ ] Docker Desktop runs, and `docker compose -f db/compose.yaml up -d --wait` reports healthy.
- [ ] The extension is installed and VS Code shows no other Java prompt.
- [ ] Three connections are saved (**QueryDoctor: Add Connection...**), all on `localhost:5433`:

  | Name | Database | User | Password from `db/.env` |
  |---|---|---|---|
  | Shop | `qd_small` | `qd_reader` | `QD_READER_PASSWORD` |
  | Shop without HypoPG | `qd_plain` | `qd_reader` | `QD_READER_PASSWORD` |
  | Benchmark | `qd_bench` | `qd_bench` | `QD_BENCH_PASSWORD` |

- [ ] **Shop** is the active connection (status bar, bottom right).
- [ ] `docs/demo.sql` is open, the font is large enough for the room, other editors are closed.
- [ ] Run one analysis before the audience arrives, so that the engine has started once.

## 1. The problem (1 min)

Show query 1. Say: an application asks for one customer's 20 newest paid orders. It is slow, and
the usual answer, "add an index", leaves open which one, in which column order, and whether
PostgreSQL would use it.

## 2. Analyze (3 min)

Place the cursor in query 1, click the pulse icon in the title bar, and pick the first entry of the list
**Which statement?** (or select query 1 first, then there is no list).

- The progress shows the stages: checking the statement, asking for the plan, testing indexes.
- Two findings are underlined. Hover over `customer_id = 128`: PostgreSQL reads all of `orders`
  (about 100,000 rows) to keep about 2,194, and then sorts them for a `LIMIT 20`.
- The report opens beside the file. The best suggestion is
  `CREATE INDEX ON orders (customer_id, status, created_at DESC);`, cost 2,743.43 to 35.09
  (98.7% lower), about 4.7 MB, evidence E2.
- Point out: equality columns first, then `created_at DESC`, which serves both the range and the
  `ORDER BY`. The warning about HOT updates is the price.
- Open **indexes not suggested, with reasons**: same-order duplicates and the planner-call budget.
- Click a finding in the report: the editor jumps to the words.
- Say: nothing was built. Each index existed only as a HypoPG hypothesis inside one read-only
  session.

## 3. Placeholders (1 min)

Select query 2 and analyze it. QueryDoctor asks for sample values, because the plan depends on
them: enter `128` and `PAID`. The result matches query 1.

## 4. Safety (1 min)

- Select query 3 (`DELETE`) and analyze it: the report says it is not supported and why. Nothing
  was sent to the planner.
- Edit query 1 while its report is open: the underlines disappear at once and the report says it is
  out of date.

## 5. Without HypoPG (1 min)

Select **Shop without HypoPG** in the status bar and analyze query 1. The status is *Partly
completed*: the same findings and the same indexes, but marked **E1, not tested**, because the
server cannot test them. Switch back to **Shop**.

## 6. Measure for real (2 min)

Run **QueryDoctor: Benchmark a Suggested Index on a Test Database...** while the report of query 1 is still
valid, and pick `orders (customer_id, status, created_at DESC)`.

- Pick **Shop** first and enter the ID `local`: the engine refuses, because `qd_small` is not marked
  as a benchmark database. Nothing was built.
- Run it again, pick the same index and **Benchmark**, ID `local`, and confirm. It builds the index in the 1M-row
  copy, times the query 30 times without and with it in alternating order, and drops it again.
- Expected for `(customer_id, status, created_at DESC)`: median about 28 ms without and about 1 ms
  with, about 96% faster; HypoPG predicted 99.7% lower cost, so the prediction agrees. Evidence E3,
  confidence high.

## 7. Does it hold up? (1 min)

From [eval/README.md](../eval/README.md), on 44 statements and the `qd_eval` database:

- **RQ2, search:** the beam search finds 100% of the best gain of a full search at every setting,
  with 3.8 to 4.8 planner calls per query instead of 8.9; single-column indexes reach only 95% on average and 37%
  in the worst case. On six wide queries the beam keeps 98.7% on average.
- **RQ3, prediction:** for 47 of 51 measured indexes the predicted and the measured direction agree
  (Spearman 0.75). The benchmark gave low confidence to both indexes that got slower.
- **TPC-H, a second schema:** on simple queries as good as here. On joins of many tables the search first kept only 52% of the best
  gain, and 78% after a fix that was made after seeing this result.
- **RQ1, findings:** 31 of 34 labelled problems found and no false alarm. Say openly that two AI models made the labels,
  not people, and that the rule for a sort under a `LIMIT` misses sorts below a join.

## If something goes wrong

| What you see | What to do |
|---|---|
| "No database connection" | `docker compose -f db/compose.yaml up -d --wait`, then analyze again |
| "The analysis engine stopped unexpectedly" | Analyze again; it starts a new engine |
| The benchmark takes long | Cancel in the notification; the index is dropped anyway |
| No HypoPG on `qd_small` | The volume is old: `docker compose -f db/compose.yaml down -v`, then up again |
