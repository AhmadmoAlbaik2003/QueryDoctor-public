# Labeling guide for reviewers (RQ1)

Thank you for helping. You decide, for each of the 44 SQL statements in `statements/`, which
problems it has. Your labels are the reference that the tool is compared against, so they must be
your own judgment.

## Rules for this task

1. **Do not run QueryDoctor or look at any of its output**, reports or results files (the folder
   `eval/results/`), until you
   have handed in your labels. Do not ask the author what the tool says.
2. **Do not discuss the labels with the other reviewer.** Agreement between the two of you is
   measured (Cohen's kappa), so it only means something if you work apart.
3. You may run any SQL you like in `psql` or another SQL tool, in particular `EXPLAIN` and
   `EXPLAIN (ANALYZE)`, and you may read the schema and `db/seed.sql`.
4. Write a short note when you were unsure. A note does not change the label.

## Setup

`START-HERE.md` in the reviewer kit says how to start the database `qd_eval` (1,000,000 orders). To
connect as `qd_reader`, which can only read:

```powershell
docker exec -it qd-reviewer psql -U qd_reader -d qd_eval
```

The tables have primary keys and three more indexes: `orders (created_at)`, `orders (region)` and
`order_items (order_id)`. Look at a plan with, for example:

```sql
EXPLAIN (ANALYZE, BUFFERS) SELECT ...;
```

## What to hand in

Fill in `my-labels.csv`, then run `.\check.cmd` and send the file that it writes. For every statement
and every problem below, write `1` if the statement has the problem and `0` if not. Leave no cell
empty. A statement can have several problems or none.

## The problems

Judge the plan PostgreSQL chooses now, on this database. The numbers are guide values that the
author fixed in advance for both reviewers. Use your judgment near the limits and add a note.

| Column | The statement has this problem when ... |
|---|---|
| `full_scan_few_rows` | A table of at least 10,000 rows is read in full (Seq Scan, also Parallel Seq Scan), and the conditions on it keep only a small part of it, about 10% or less. |
| `sort_for_limit` | The statement has `ORDER BY ... LIMIT n`, and the plan sorts many more rows than it returns: at least 10 × n rows and at least 1,000 rows, all sort keys from one table. |
| `estimate_gap` | In `EXPLAIN ANALYZE`, a step's estimated rows and actual rows differ by a factor of 5 or more, and the larger of the two is at least 100. A step that a LIMIT stopped early does not count when it returned fewer rows than estimated. |
| `many_join_lookups` | A Nested Loop join looks into its inner table about 1,000 times or more. |
| `bitmap_scan_could_be_better` | A Bitmap Heap Scan finds about 1,000 rows or more and either combines several indexes (BitmapAnd), still filters away rows that the index found, or passes its rows on to a sort. |
| `limit_without_order` | The statement has a LIMIT but no ORDER BY, so which rows come back is not defined. |
| `missing_join_condition` | Two tables in FROM are not connected by any condition, so every row of one is combined with every row of the other. |
| `not_equal_condition` | A condition uses `<>` or `!=`, which an ordinary index cannot serve as a narrow lookup. |

## Questions

Ask the author only about the task itself (how to connect, what a column means), never about a
specific statement.
