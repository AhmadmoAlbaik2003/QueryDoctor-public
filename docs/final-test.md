# Final test

Done on 26 December 2026 on Windows 11 with PostgreSQL 18.7 and HypoPG 1.4.6, on the code of version 0.1.2 and the
fixes below, which were then released as version 0.1.3. No test can prove that no bug is left. This page says what was tested, what was
found, and what was not tested.

Two rules were set before the test. A bug gets a failing test first and then a fix. The analysis itself (which SQL is
accepted, findings, suggestions, ranking) is not changed, because the results of the report were measured with it.
Bugs there are listed below as known limits.

## What was tested

| Test | Result |
|---|---|
| All test suites and code checks, twice in a row from a fresh copy | passed both times: 876 tests, none skipped; the tests run 97.8% of the engine lines and 98.9% of the extension lines |
| The package installed in an empty VS Code profile without any other Java | passed, 22 tests |
| The same code on Linux with Java 21, on GitHub: engine, evaluation and extension, without the tests in a real VS Code | passed: 719 Java and 135 extension tests, none skipped. The first run stopped before the Java tests, because Maven Central refused a download; Maven now tries more often |
| Would the tests notice a mistake? (PIT) | 639 of 655 small changes are caught (98%) |
| Known security problems in the npm packages | none |
| Five AI agents read all code; every suspicion was then reproduced or dropped | the lists below |
| About 110 statements on unusual tables: quoted, Arabic and emoji names, 0 to 1,600 columns, views, partitions, invalid indexes, no rights | the lists below |
| 1,000 random valid queries | all completed; PostgreSQL planned the same query each time; no wrong place marked, no existing index suggested, no change left behind |
| The 1,254 suggestions of these queries, built as real indexes | PostgreSQL used 1,184 (94%); see the limits |
| 60 requests at once, half cancelled; the smallest and largest settings; 5 MB of SQL | clear answers, and the next request worked |
| Database frozen, stopped, or with a new password; engine ended during a benchmark | clear messages; no session stayed open |
| Marker password and marker values in the log and the command line | not found |
| Result pages in 8 states, 3 themes and 3 widths | two small bugs, fixed |
| The [demo script](demo.md) in a real VS Code window | works as written after one correction |
| RQ1 findings and RQ2 results after all fixes | the same as before; in RQ2 only the times differ |
| Numbers of RQ1, RQ2, RQ3 and TPC-H in the report text against the result files | no difference found |

![The report beside the query in VS Code](figures/final-test-report.jpg)

A version of the random queries stays in the project: `GeneratedQueriesIT`, with 100 queries and a fixed seed.

## Bugs found and fixed

| Bug | Severity |
|---|---|
| A result too large for the memory ended a benchmark with a wrong message, and its index stayed in the benchmark database | High |
| A lost connection also left the index there until the next benchmark. Now a new session removes it, if the server can be reached | Medium |
| A wrong `querydoctor.javaPath` stopped the extension until the window was reloaded | High |
| "Analyze Again" analyzed another file when the user had changed the editor meanwhile | High |
| Certain unreadable bytes on the input ended the engine | Medium |
| `benchmarkSeconds` did not limit the analysis inside a benchmark | Medium |
| A cancelled benchmark did not say that its index could not be removed | Medium |
| A benchmark with only one run could get a high confidence. Now it needs five | Medium |
| A measured index still had the warning "Not tested" or "The estimated gain is small" | Medium |
| Editing a connection made it the active one without saying so | Medium |
| An SQL string of about ten million characters caused an error | Low |
| Gains were rounded to 100% or 0%, and small row counts to 0 | Low |
| Advice named the wrong setting for untested indexes; "No database connection" for refused SQL; "1 indexes" | Low |
| The command line returned exit code 1 for a partly completed benchmark | Low |
| Long names made the page scroll sideways; the Copy button had no edge in high contrast | Low |
| The engine did not start from a folder with characters outside the Windows language setting. Fixed for an installed Java; see the limits for the Java in the package | Medium |

## Known limits of the analysis, not fixed

The first two matter most.

| Example | What happens |
|---|---|
| `FROM "public.t"`, a table with a dot in its name | Read as schema `public`, table `t`. If that exists, the wrong table is analyzed |
| Two or more blank lines inside a statement | Refused with "could not be parsed" |
| `-5::int`, a domain based on another domain, some string forms such as `E'...'` | Refused, although PostgreSQL accepts them |
| `FROM Über` without quotes | "Does not exist", because the capital letter is changed in another way than in PostgreSQL |
| The sample value `abc::char` | Cut to one character, as `CAST(... AS char)` does. Found by reading the code only |
| More than 32 columns compared with `=` | The suggested index has too many columns for PostgreSQL |
| About 640 conditions | Took 15 seconds, and a cancel waits for the current step |
| A table with row-level security | HypoPG refuses it, so nothing is tested. Its policy function runs while PostgreSQL plans, in a read-only transaction |
| A user-defined operator in the schema of the connection | It can run during the analysis, in a read-only transaction |
| A saved plan of another query on the same tables | Accepted, so the findings do not fit |
| A saved plan with an empty hash join or a combined bitmap scan | Can report a wrong row estimate that is none, and lower the confidence |
| A saved plan with a Memoize step | The number of lookups in the finding is too high |
| A table with child tables (inheritance) | Accepted, but scans of the children get no suggestion |
| `ORDER BY a NULLS LAST` with `a = 5` in the condition | The order is not used for an index |
| A database without HypoPG | Can suggest a weaker index although a better one exists already |
| A connection with another schema than `public` | The `CREATE INDEX` text leaves out the schema of a table in `public` |
| An analysis while a benchmark runs on the same database | Can see the temporary index of the benchmark |
| 70 of the 1,254 suggestions above | PostgreSQL did not use the real index. For 19 more the real cost was far from the estimate, mostly with `LIMIT 1` |

Smaller things: placeholders above `$9999` are read wrongly; two VS Code windows that save a connection in the same
milliseconds can lose one (not reproduced); the Copy buttons of a report have the same name for a screen reader; the status word has
less contrast than recommended in the light theme, because it uses the colors of VS Code; thousands of nested parentheses
take about eight seconds until they are refused.

## Not tested

macOS and Linux desktops, a connection pooler such as PgBouncer, a computer that never had Java (the package test hides
it instead), and whether a person understands the report (NFR-06, checked by AI only).
The question "Build a real index?" was not seen in the real window, because VS Code shows no such window during a
test; a test checks its text.
