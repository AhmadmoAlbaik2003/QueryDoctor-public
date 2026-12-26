# QueryDoctor engine

Analyzes one PostgreSQL `SELECT` and suggests indexes. It only plans the statement and never runs it.

Build one runnable file (needs JDK 21 or newer and Maven), from the project folder:

```powershell
mvn -f engine/pom.xml package
```

Start the test database (see [db/README.md](../db/README.md)) and analyze the running example. The
password is `QD_READER_PASSWORD` from `db/.env`. The engine asks for it, or reads it from the
environment variable `QUERYDOCTOR_PASSWORD`:

```powershell
java -jar engine/target/querydoctor.jar --file db/running-query.sql --port 5433 --database qd_small --user qd_reader
```

To time the suggestions as real indexes (E3), point it at the benchmark database of
[db/README.md](../db/README.md). It analyzes the statement there, then builds each suggested index,
runs the statement 30 times without and with it in alternating order, and drops the index again:

```powershell
java -jar engine/target/querydoctor.jar --file db/running-query.sql --port 5433 --database qd_bench --user qd_bench --benchmark local
```

Run the jar without options to see all of them. Use `--database qd_plain` to see the report of a
server without HypoPG: the same indexes, but marked as not tested.

The packages follow the components of Figure 3.8 in the report. [`docs/design-map.md`](../docs/design-map.md) finds
every element of the figures in the code.

| Group | Package | Task |
|---|---|---|
| | `cli` | Command line and text report |
| | `rpc` | JSON-RPC Handler: serves the VS Code extension, see [PROTOCOL.md](PROTOCOL.md) |
| | `coordinator` | Coordinator: the only way in, runs the stages in order, enforces deadline and cancel |
| Analysis core, no input or output | `parse` | Check the SQL, find its conditions, rules on the SQL alone |
| | `plan` | Read EXPLAIN JSON and find problems in it |
| | `candidate` | Propose indexes and choose which ones to test |
| | `rank` | Order the tested indexes (Ranker), then add warnings and build the report (Report Builder) |
| Database adapters | `db` | Everything that talks to PostgreSQL, HypoPG trials and benchmarks included |
| Used by all | `model` | Records and enums that the stages pass on, by topic: `query`, `schema`, `plan`, `index`, `analysis`, `benchmark` |
