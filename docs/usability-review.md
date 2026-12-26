# Usability review (NFR-06)

NFR-06: *From the report alone, a reviewer can find the evidence and see why a candidate is not yet
tested.* A person who did not build QueryDoctor answers the questions of
[`TRYOUT.md`](../eval/tryout-kit/TRYOUT.md). Do not show them this page.

**Passed** when 1c, 2a and 2b are right without help. The other answers show what to improve.

| Question | Right when the answer says |
|---|---|
| 1a | It reads the whole `orders` table to keep few rows, or sorts many rows to return 20 |
| 1b | `orders (customer_id, status, created_at DESC)` |
| 1c | The planner's estimated cost falls by about 98.7% (from about 2,744 to 35) with a hypothetical index; no real index was built |
| 2a | No |
| 2b | HypoPG is not installed on that database |
| 2c | The gain is unknown |

## Result

On 26 December 2026 the author decided to do without an outside person and to have an AI model do the test. No person
has done it, so the table stays empty. The checks by AI are below.

| | |
|---|---|
| Date, reviewer (initials), Windows version | |
| Java on that computer before (`java -version`) | |
| Installed and started without an error | |
| 1a, 1b, 1c | |
| 2a, 2b, 2c | |
| Ease of understanding, 1 to 5 | |
| Unclear or missing | |
| NFR-06 passed | |

## Check with an AI model (26 December 2026)

A separate Claude Sonnet 5.6 agent got only the visible text of the two report pages
([first](../eval/results/2026-12-26/usability-ai/first.txt), [second](../eval/results/2026-12-26/usability-ai/second.txt)) and
the questions. It did not install or operate anything. This shows that the answers are on the page, not that a
person finds them.

| Question | Answer | Right |
|---|---|---|
| 1a | Reads the whole `orders` table for about 2,275 rows, then sorts them to return 20 | yes |
| 1b | `orders (customer_id, status, created_at DESC)` | yes |
| 1c | Estimated cost 2,745.59 to 33.86, 98.8% lower, with a hypothetical index; "apparently" no real index | yes |
| 2a | No | yes |
| 2b | HypoPG is not installed | yes |
| 2c | Unknown | yes |
| Ease, 1 to 5 | 3 | |

What it criticized, most useful first:

- Not said outright: no real index was built. Nor whether to create one of the suggestions or all.
- Not explained: HypoPG, hypothetical index, evidence E1 to E3, why the confidence is only medium, HOT updates.
- Without HypoPG, nothing says what to do next, and nine indexes are left out because "the budget allows testing only 3
  candidates", although none is tested.
- A `Limit` with a lower cost than the `Sort` below it looks wrong to somebody who does not know that a LIMIT stops early.
- "1 plans requested".

### Again with version 0.1.1

Version 0.1.1 changes the wording of the page, not the analysis: RQ1 and RQ2 give the same results. Another agent of the
same model answered the questions from the [new](../eval/results/2026-12-26/usability-ai/0.1.1/first.txt)
[pages](../eval/results/2026-12-26/usability-ai/0.1.1/second.txt). All answers were right again. 1c is now read from the page
("No real index was built") and not guessed. The rating stayed at 3 of 5: the details still need some knowledge of
PostgreSQL. A few more wordings were changed after this check and not rated again.

Still open: no advice on creating an index on a busy table, no explanation of "range condition" and of the order of the
columns, and no word on what the requested plans were for.

## Second check with an AI model, on queries it was not made for (26 December 2026)

Claude Opus 5.6 went through the questions of `TRYOUT.md` with the final pages of version 0.1.1, and then read the pages of
four TPC-H queries ([H14](../eval/results/2026-12-26-tpch/usability/H14.txt), [H17](../eval/results/2026-12-26-tpch/usability/H17.txt),
[H21](../eval/results/2026-12-26-tpch/usability/H21.txt), [Q03](../eval/results/2026-12-26-tpch/usability/Q03.txt)). The same model
helped to write QueryDoctor, so it knows the terms and is **not** a neutral reader. Installing and operating the package
is covered by `npm run test:package`.

| Question | Found on the page |
|---|---|
| 1a to 1c, 2a to 2c | All six answers, as in the table above. 1c, 2a and 2b, which decide, are stated in plain words |
| Ease, 1 to 5 | 3 |

**NFR-06 is met on the two pages of the test, as judged by AI models. It is not confirmed for people.**

What the TPC-H pages showed:

| Page | Problem | Weight |
|---|---|---|
| H21 | "No new index is expected to help this query" is wrong: only 3 of 12 possible indexes were tested, and an untested one lowers the estimated cost by 66% | serious |
| H21, H17 | "Better candidates already reached the limit of 3", although the tested ones brought nothing. This hides that a larger limit would help | serious |
| H14 | Confidence "medium" for an index that made the query twice as slow when measured. The page does say that costs are not run times and how to measure | medium |
| Q03 | "GROUP BY and HAVING are not supported" is clear, but there is no hint to analyze the query without them | small |
| all joins | A column without its table name is refused, even when only one table has it | medium |

Version 0.1.2 fixes the first two: H21 now gets the index that was left out, and whenever possible indexes were not tested, the page
gives their number and the setting that allows more. The others are open.

## Check of the released version 0.1.2 with an AI model (26 December 2026)

Claude Opus 5.6 answered the questions again from the pages of version 0.1.2 ([first](../eval/results/2026-12-26-v0.1.2/usability/first.txt),
[second](../eval/results/2026-12-26-v0.1.2/usability/second.txt)), and this time also looked at pictures of the rendered pages. It helped to write
QueryDoctor and knew the expected answers, so this shows that the answers are on the page, not that they are easy to find.

| Question | Answer on the page | Right |
|---|---|---|
| 1a | About 2,275 rows are sorted to return 20; all of `orders` is read to keep them | yes |
| 1b | `orders (customer_id, status, created_at DESC)`, named in the headline | yes |
| 1c | Estimated cost 2,745.59 to 33.86, 98.8% lower, with a hypothetical index. "No real index was built" | yes |
| 2a | No: "it was not tested" in the headline | yes |
| 2b | HypoPG is not installed in this database | yes |
| 2c | "The gain is unknown" | yes |
| Ease, 1 to 5 | 3 | |

**NFR-06 is met on these pages, as judged by AI models. It is not confirmed for people.**

Pages of TPC-H queries (same folder): on H06 the headline says that no tested index helps and that not all were tested. The advice to raise
the setting is right there: with ten tests the search finds an index that lowers the estimated cost by 8%, and for H12 one with 33%.

New points, none of them hides an answer:

- The number of untested indexes stands at the end of a long paragraph above the suggestions and is easily missed.
- After "10 more possible indexes were not tested", a reader may doubt a suggestion that already lowers the cost by 98.8%.
- On H06 the finding says that an index "may avoid" reading the whole table, while the headline says that no tested one helps.
- H14 still shows confidence "medium" for an index that doubled the measured time.
