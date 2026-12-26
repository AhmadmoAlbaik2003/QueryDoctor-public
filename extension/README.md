# QueryDoctor for VS Code

Explains why a PostgreSQL `SELECT` is slow and tests which B-tree index would help, without creating one.

## Use

1. Open a SQL file and place the cursor in a query, or select it.
2. Run **QueryDoctor: Analyze Query** (command palette, context menu or the pulse icon in the title bar).
3. The first time, enter a connection. A user that may only read is enough.
4. Read the underlines and the report. **Copy** puts the `CREATE INDEX` statement on the clipboard.
   QueryDoctor never runs it.

| Command | Purpose |
|---|---|
| Analyze Query | Analyzes the selection. Without one, asks which statement of the file. |
| Analyze Query with a Saved Plan... | Also reads the saved output of `EXPLAIN (ANALYZE, FORMAT JSON)` for the query. |
| Select Connection... | Picks a connection, or edits, tests and removes one. |
| Add Connection... | Asks for a new connection and tests it. |
| Benchmark a Suggested Index on a Test Database... | After an analysis: builds the suggestion you pick as a real index on a benchmark database, times the query without and with it, and drops it again (E3). |
| Show Last Report | Opens the report again. |

What the evidence levels mean:

- **E1:** follows from the query only, not tested. This is all there is without a connection or HypoPG.
- **E2:** the planner would use the index and expects a lower cost. Tested with HypoPG, so nothing was built.
- **E3:** measured with a real index on a benchmark database. Only the benchmark command does this.

Query values such as `$1` are asked for, because the plan depends on them.

## Safety

- Nothing runs before you start a command, and nothing runs in a folder you do not trust.
- The database is only read. Normal analysis never runs `CREATE INDEX` or `EXPLAIN ANALYZE`.
- The benchmark command asks first, and the engine refuses any database that is not marked
  `querydoctor-benchmark:ID` with the ID you give, owned by the connecting user. Use a copy for testing
  and a separate connection for it (`../db/create-benchmark.sh`).
- Passwords are in the credential store of your system (VS Code SecretStorage). They are never in the
  settings, the workspace, the log, the report or the arguments of a program.
- A remote server must use encryption and prove its identity. For a private certificate authority,
  choose its root certificate file when you add the connection.

## Settings

`querydoctor.deadlineSeconds`, `querydoctor.plannerCallBudget`, `querydoctor.beamWidth`,
`querydoctor.maxKeyColumns`, `querydoctor.benchmarkRuns` and `querydoctor.javaPath`.
The package is for Windows on x64 and brings its own Java runtime.

## Develop

```
mvn -f ../engine/pom.xml package     # builds the engine that is copied into dist/
npm ci
npm test                             # unit tests and the real engine, without a database
npm run test:vscode                  # inside VS Code, needs the database of ../db
npm run package:win                  # querydoctor-win32-x64.vsix, with a Java runtime made by jlink from Temurin (TEMURIN_HOME)
npm run test:package                 # builds the package, installs it in an empty profile and tests it
```

Open this folder in VS Code and press F5 to try it.

| In `src/` | Task |
|---|---|
| `extension.ts` | Registers commands and the status bar item |
| `settings.ts` | The settings of the user |
| `commands/` | One file per command: statement, sample values, progress, cancel |
| `connections/` | `profiles` is what the user does with connections, `profileForm` asks for one, `profileStore` saves them |
| `engine/` | `engine` starts, watches and restarts it; `protocol` has the types of `../engine/PROTOCOL.md`, `parse` checks each reply |
| `editor/` | Underlines, hover, quick actions, report panel |
| `pages/` | The report page and the benchmark page, with their shared parts in `html` |
| `text/` | Finds statements and placeholders in SQL; the words shown to the user |
