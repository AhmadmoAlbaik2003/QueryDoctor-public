# QueryDoctor

QueryDoctor explains why a PostgreSQL `SELECT` is slow and suggests B-tree indexes. It tests each
suggestion with a hypothetical index (HypoPG), so it never builds one in your database. A separate
command can time the suggestions as real indexes on a benchmark copy.

It has three parts:

| Folder | What it is |
|---|---|
| [`extension/`](extension/README.md) | The VS Code extension: underlines, hover, quick actions and a report page |
| [`engine/`](engine/README.md) | The Java 21 engine that does the analysis; also a command-line tool. The extension talks to it over [JSON-RPC](engine/PROTOCOL.md) |
| [`db/`](db/README.md) | A Docker test database: PostgreSQL 18 with HypoPG and sample shop data |

[`eval/`](eval/README.md) holds the evaluation (RQ1–RQ3), and
[`docs/final-test.md`](docs/final-test.md) has the last full test, [`docs/security-tests.md`](docs/security-tests.md) maps each risk of Table 3.12 to its tests.
[`docs/cleanup-plan.md`](docs/cleanup-plan.md) says how the code is divided and why.
[`docs/design-map.md`](docs/design-map.md) finds each element of the design figures of the report in the code.
[`docs/quality-roadmap.md`](docs/quality-roadmap.md) says how the quality of the code is measured and kept.

## Try it

You need Docker Desktop and VS Code 1.110 or newer. QueryDoctor supports PostgreSQL 18; on
any other version, which was not tested, the report shows a warning.

1. Start the test database (about two minutes the first time):

   ```powershell
   Copy-Item db/.env.example db/.env
   docker compose -f db/compose.yaml up -d --build --wait
   ```

2. Install the extension from `querydoctor-win32-x64.vsix` (Extensions view, `...`, **Install from
   VSIX...**). The Windows package brings its own Java runtime.
3. Open [`docs/demo.sql`](docs/demo.sql), run **QueryDoctor: Analyze Query** and enter the connection
   `localhost`, `5433`, `qd_small`, `qd_reader`, the password `QD_READER_PASSWORD` from `db/.env`,
   schema `public`.

[`docs/demo.md`](docs/demo.md) walks through everything step by step.

## Build and test

Needs JDK 21 or newer, Maven, Node.js 22 and Docker. This runs every test and code check and measures
the coverage, in about two minutes. VS Code opens a few times meanwhile:

```powershell
powershell -ExecutionPolicy Bypass -File scripts/test-all.ps1
```

The logs and coverage reports are in `target/test-all/`. Each step alone:

```powershell
mvn -f engine/pom.xml package                     # engine/target/querydoctor.jar
mvn verify -Pintegration                          # all Java tests; starts its own database
mvn verify -Pquality -DskipTests                  # SpotBugs looks for likely bugs in the Java code
cd extension
npm ci
npm run check                                     # types, and Biome looks for likely bugs
npm test                                          # the same, then the unit tests
npm run coverage                                  # unit tests with coverage, in out/coverage/
npm run test:vscode                               # in a real VS Code, with the database of db/
npm run package:win                               # querydoctor-win32-x64.vsix
npm run test:package                              # the same, then installs and tests it without any other Java
```

The last two put a Java runtime into the package, so they need a JDK 25 from
[Eclipse Temurin](https://adoptium.net), whose license allows passing it on. When `JAVA_HOME` is another Java,
name the folder of Temurin first:

```powershell
$env:TEMURIN_HOME = "C:\path\to\jdk-25"
```

GitHub also builds the package after every push and keeps it for 30 days under the artifacts of the run. It checks the
libraries for known security problems there too, and again every Monday.

The full build fails when the coverage drops below the limits in `engine/pom.xml` and
`extension/.c8rc.json`. To see whether the tests would notice a mistake in the analysis, this changes
the code in more than 600 small ways and lists each change that no test caught (about two minutes):

```powershell
mvn -f engine/pom.xml -Pmutation test-compile pitest:mutationCoverage   # engine/target/pit-reports/
```

## Limits of version 0.1.3

- Windows on x64 only. macOS and Linux were not tested, and there is no package for them.
- Tested with PostgreSQL 18. Other versions work with a warning in the report.
- Not tested behind a connection pooler such as PgBouncer. Connect to the server directly.
- One `SELECT` at a time, of the subset below, and only B-tree indexes on plain columns.
- A sort for a `LIMIT` is not reported when a join lies between the two steps of the plan. Index suggestions for
  such a query do not depend on that finding.
- Only three indexes are tested per query. In joins of many tables the best one can be left out; the report then says how
  many were not tested. More tests help: raise the setting "Planner Call Budget" ([TPC-H results](eval/tpch/README.md)).
- SQL that PostgreSQL accepts can still be refused: two or more blank lines inside a statement ("could not be parsed"), a
  cast of a negative number such as `-5::int`, or a name with a non-English capital letter written without quotes.
- A quoted table name with a dot in it, such as `"public.t"`, is read as schema and table, so another table can be analyzed.
- A saved plan is not compared with the statement. Use the plan of the same query, or the findings do not fit.
- Tables with row-level security get no tested suggestions. Planning such a query, or one with user-defined operators,
  can call functions of the database, always inside a read-only transaction.
- The Java inside the package does not start from a folder whose name has characters outside the Windows language
  setting. Then set `querydoctor.javaPath` to another Java. More rare cases are in the [final test](docs/final-test.md).
- No person outside the project has tested yet how easy the report is to understand, only an AI model
  ([result](docs/usability-review.md)).
- The estimated gains are planner costs, not times. Only the benchmark measures times.

## How it decides

1. **Admit.** One `SELECT` of the supported subset: tables of the chosen schema, inner joins, `AND`
   conditions on plain columns, `ORDER BY` and `LIMIT`. Anything else, and anything that could
   change data, is refused with a reason.
2. **Plan.** `EXPLAIN (FORMAT JSON)` in a read-only session. The query itself never runs.
3. **Find.** Rules on the plan name the problem: a full scan that keeps few rows, a sort under a
   `LIMIT`, a wrong row estimate, many nested-loop lookups.
4. **Propose.** Candidate keys follow from the conditions: equality first, then a range or the
   `ORDER BY`. A beam search keeps the best few of each width.
5. **Test.** Each candidate is created as a hypothetical index and the query is planned again. Only
   a candidate the planner uses and that lowers the cost is suggested.
6. **Rank and explain.** Best first, with the cost change, the size and the warnings.

Every suggestion says how far it was checked: **E1** follows from the query only, **E2** was tested
with HypoPG, **E3** was measured as a real index on a benchmark database.
