# Release test plan

The final check of QueryDoctor before release. Written 22 December 2026 against commit `af5788b`.

## 1. Where testing stood at the start

All 422 tests passed:

| Suite | Tests | Needs |
|---|---|---|
| Engine unit | 278 | nothing |
| Engine integration (`*IT`) | 77 | Docker |
| Evaluation unit / integration | 14 / 3 | nothing / Docker |
| Extension unit | 29 | engine jar |
| Extension in a real VS Code | 21 | Docker, VS Code |

Engine coverage, measured with JaCoCo:

| Package | Unit tests only (line / branch) | With integration tests |
|---|---|---|
| `candidate` | 99% / 98% | 99% / 99% |
| `parse` | 97% / 89% | 97% / 89% |
| `plan` | 97% / 87% | 97% / 88% |
| `model` | 95% / 79% | 98% / 83% |
| `rank` | 84% / 76% | 100% / 97% |
| `rpc` | 73% / 93% | 86% / 94% |
| `cli` | 53% / 42% | 57% / 45% |
| `core` | 40% / 25% | 95% / 87% |
| `db` | 11% / 8% | 90% / 85% |
| **Engine** | **69% / 72%** | **91% / 87%** |

The evaluation module has 61% / 63% with unit tests.

Extension coverage by unit tests: **51% of lines**. `engine.ts` has 90%, and the other tested files 96% or
more. `profiles.ts`, `analyze.ts`, `results.ts`, `benchmark.ts` and `extension.ts` have 0%: only the
VS Code tests run them. The branch figure (90%) looks better than it is, because a file that never
ran counts as a single branch.

## 2. Problems to settle

Found by reading the code for this plan. Each gets a failing test first, then a fix.

| # | Problem | Where | Module |
|---|---|---|---|
| P1 | **Saved connections can be lost.** If `connections.json` is damaged or cannot be read, it is treated as "no connections". The next save then overwrites the file with only the new one. | `Profiles.all`, `profiles.ts` | T4, fixed |
| P2 | **No warning on another PostgreSQL version.** The report supports only version 18. The engine shows the version but never checks it, so on version 16 the user is not told that the result is untested. | `DatabaseSession`, `AnalysisCoordinator` | T2, fixed |
| P3 | **Java 21 is promised but not tested.** All tests ran on JDK 25. | README | T6, passed |
| P4 | **NFR-04 asks for start-up and shutdown tests on each desktop system.** Only Windows is tested, and only a Windows package exists. | report, Table 3.4 | T7, Windows only |

## 3. Approach

| Level | Question it answers | Tools |
|---|---|---|
| Unit | Is each class right, including its error paths? | JUnit, Mocha |
| Integration | Do the SQL, HypoPG and the real process work? | Testcontainers, PostgreSQL 18 |
| System | Does the whole extension work in VS Code? | `@vscode/test-electron` |
| Acceptance | Does the packaged product meet every FR and NFR? | the VSIX and a checklist |

**What gets a unit test:** every class with logic. Plain records and enums do not, because a test
would only repeat the declaration.

**What is not faked:** whether a catalog query or HypoPG call is correct. A fake database would only
return what the test told it to. Those stay integration tests. A small fake JDBC connection is
used only for failures that a real server will not produce on request, such as a failed `DROP INDEX`.

**Coverage targets**, enforced by the build once they are reached:

- Engine, unit tests only: at least 85% of lines, leaving out `DatabaseSession`, `CatalogReader`,
  `HypotheticalIndexEvaluator` and `BenchmarkRunner`.
- Engine, all tests: at least 93% of lines and 88% of branches.
- Extension, unit tests: at least 85% of lines.

Coverage shows only that code ran, not that a test would notice a bug. T6 checks that separately.

## 4. Modules

One module per turn. A module is done when its tests pass, the full suite still passes, and any bug
it found is fixed or listed.

### T0. Test tooling (done 22 December)

- JaCoCo in the root `pom.xml`: `target/site/jacoco-unit` after `mvn test`, and `jacoco-all` after
  `mvn verify -Pintegration`. The engine that `EngineProcessIT` starts is counted too.
- `npm run coverage` in `extension/`. The unit tests are no longer bundled, because a bundle made
  every file look 100% covered.
- `scripts/test-all.ps1` runs every suite side by side in about 85 seconds. `-Only 'Java unit'` runs one part.
  Checked: it reports a failing test, a failed build and a part that hangs.
- The build enforces the coverage targets from T6 on, because they are not reached yet.

### T1. Engine: reports and command line (done 22 December)

49 new tests, 471 in all. Unit coverage of the engine rose from 69% to 77% of lines.

- `ReportFormatterTest`: every kind of analysis and benchmark report. `ReportFormatter` is at 100%.
- `ReportJsonTest` and the extension's `contract.test.ts` use the same files in
  `engine/src/test/resources/protocol/`, so the engine and the extension cannot drift apart. After an
  intended change: `mvn -pl engine test -Dtest=ReportJsonTest -Dquerydoctor.updateProtocol=true`, then
  check the difference in Git.
- `RecommendationExplainerTest`: limitations and warnings for each kind of result.
- `MainTest`: every option, limits, encodings, exit codes, and no password without a terminal. The rest of
  `Main` starts the `--stdio` server (`EngineProcessIT`) or asks for a password in a real terminal.
- Fixed: the command line printed "HypoPG predicted 0.0% lower cost; direction differs" when there was
  no usable prediction. Now it prints no prediction.

### T2. Engine: database and flow logic (done 22 December)

103 new tests, 574 in all. Unit coverage of the engine rose from 77% to 89% of lines, and to 91% without the
four SQL classes, so the target of 85% is met. With all tests it is 97%.

- `DatabaseExceptionTest`: every SQLSTATE group. `SessionManagerTest`: the real driver against a small fake
  server (refusal, no password, no answer, no encryption, IPv6).
- `DatabaseSessionTest`, `HypotheticalIndexEvaluatorTest`, `BenchmarkRunnerTest`: failures from a scripted
  connection (`FakeDatabase`).
- `AnalysisControlTest`, `BenchmarkChoiceTest`: cancel at any moment; which indexes are measured.
- `BenchmarkIT`: the server ends the session between two indexes. The first result is kept, and the
  next benchmark removes the index left behind.
- P2 fixed: the report warns when the server is not PostgreSQL 18. Tested so far only on version texts;
  T5 checks it on a real older server.
- Checked: with four safety features switched off one at a time, a test failed each time.

### T3. Engine: remaining branches and hostile input (done 22 December)

96 new tests, 670 in all. Unit coverage of the engine is now 90% of lines and 90% of branches.

- `PlanRulesTest`: every plan rule just below, at and just above each of its limits.
- `HostileSqlTest`: 6,000 damaged versions of the evaluation statements, with a fixed seed, plus very
  deep nesting. Each is accepted or refused with a reason. An accepted one is checked a second time and
  goes through the index search.
- `HostilePlanTest`: 6,000 damaged plans. `HostileMessageTest`: 2,400 damaged messages and 5,000 damaged
  headers.
- `SqlFeatureExtractorTest`: 35 more rare forms of SQL that must be refused.
- Result: no crash, no hang and no new bug.

### T4. Extension (done 22 December)

82 new tests, 752 in all. Unit coverage of the extension rose from 51% to 99% of lines (97% of branches).

- `test/support/vscode.ts` stands in for the `vscode` module, so these tests need no VS Code window.
- `profiles`, `analyze`, `results`, `benchmarker`, `engineStart` and `extension`: every question answered,
  refused or cancelled; stale results; two analyses at once; a wrong, old, silent or stubborn Java.
- P1 fixed. A damaged `connections.json` is reported, its good entries are kept, and the file is copied to
  `connections.damaged-*.json` before anything is written. A file that cannot be read is never replaced.
  The problem was larger than expected: valid JSON that is no list also stopped the extension from starting.
- Checked: with six safety features switched off one at a time, a test failed each time.

### T5. Integration and system gaps (done 22 December)

34 new tests, 786 in all.

- `EvaluationStatementsIT`: all 44 supported statements give a complete report. Every suggested index was
  built for real, and PostgreSQL used each one. All 12 unsupported statements are refused with a reason.
- `OldServerIT`: a real PostgreSQL 17 gives the P2 warning. A server that freezes runs into the time limit,
  and one that stops gives a clear message. Needs the image `postgres:17-bookworm`.
- `EngineProcessIT`: 200 analyses in a row with one engine, every fifth cancelled. No database session, thread
  or memory adds up.
- `BenchmarkIT`: a second benchmark is refused while the first goes on; a table owned by someone else is
  not touched.
- VS Code: the database with 1,000,000 orders needs less than 10 of the 30 seconds.
- `EvalMainTest` found five small bugs in the evaluation program, all fixed: an empty or missing statement folder
  replaced good results, an unknown option was ignored, and damaged or missing files were not named.
  The published results are not affected.

### T6. Quality of the tests (done 22 December)

43 new tests, 829 in all.

- **Mutation testing** (PIT, `candidate`, `parse`, `plan`, `rank`): 642 small changes to the code. At first the
  tests caught 88%, now 97%. The gaps were the scoring formula (Equation 3.1), what the search keeps at its limits,
  queries with several tables, and which reason a refusal gives. One of the 17 left over was a gap and got its
  test afterwards. The others change nothing that a user or the planner could see, or are covered by tests that
  are too slow to repeat for every change. No fault in the product was found. The build asks for 90%.
- **Coverage limits** of section 3 are now enforced, by `mvn verify -Pintegration`, `npm run coverage` and
  `scripts/test-all.ps1`.
- **P3 closed:** every suite also passes on Java 21 (Temurin 21.0.13.1), not only on 25.
- **Known vulnerabilities:** none in the 6 Java libraries (OSV database) and none in the shipped npm library.
  `npm audit` reports 6 of moderate severity in tools for testing and packaging. They are not in the package.

### T7. Release candidate (done 22 December, except for what needs a person)

- The version is `0.1.0` in Maven and in the extension.
- **`npm run test:package`** is new. It builds the VSIX, checks that it holds only the extension, the engine
  and the Java runtime, installs it in an empty VS Code profile, hides every other Java, and runs all
  functions on the installed files. It fails if the engine still runs after VS Code was closed.
- The checklist of section 6 was done in the real window of the installed package. It found three faults that
  the other tests could not see, because they replace the window. All are fixed and have a test:
  - With the cursor outside every statement, such as in the comment above the query, the list of statements
    highlighted nothing. Enter closed it and nothing happened.
  - The benchmark page mixed the names of the numbers with their values.
  - After a refusal, the benchmark page still spoke of 30 timed runs.
- **P4 decided:** version 0.1.0 is for Windows on x64. The README says so.

## 5. Requirements and their tests

| Requirement | Covered now by | Added by |
|---|---|---|
| FR-01 Submit a statement | VS Code tests, `sql.test.ts` | T4 |
| FR-02 Connect | `DatabaseIT`, `EncryptionIT` | T2, T4 |
| FR-03 Check and parse | `SqlFeatureExtractorTest` | T3, T5 |
| FR-04 Catalog and plan | `DatabaseIT`, `ExecutionPlanParserTest` | T3 |
| FR-05 Findings | `PlanDiagnosisTest` | T3, T6 |
| FR-06 Candidates | `CandidateSearchTest` | T6 |
| FR-07 HypoPG trials | `EvaluatorIT` | T2 |
| FR-08 Results in the editor | VS Code tests, `report.test.ts` | T1, T4 |
| FR-09 Failure and cancel | `AnalysisIT`, `EngineProcessIT` | T2, T4, T5 |
| FR-10 Benchmark | `BenchmarkIT` | T2, T4, T5 |
| NFR-01 Responsiveness | `DeadlineTest`, VS Code tests | T5 |
| NFR-02 Security | see `security-tests.md` | T2, T7 |
| NFR-03 Reliability | `EngineProcessIT`, VS Code tests | T5 |
| NFR-04 Compatibility | Windows, PostgreSQL 18 only | T5, T6, T7 |
| NFR-05 Maintainability | rules tested on saved plans | T3 |
| NFR-06 Usability | not tested | section 6, by AI models only |

FR-11 is future work and is not tested.

## 6. Acceptance checklist

Done on 22 December in the installed VSIX, following `demo.md`, with keystrokes sent by a script.

- [x] Installs and starts without Java. Java was hidden on this computer; a computer that never had it
      was not available.
- [x] Add a connection; a wrong password gives a clear message.
- [x] Analyze the demo query: two findings, best index `(customer_id, status, created_at DESC)`.
- [x] The suggested `CREATE INDEX` runs, and PostgreSQL uses the index (`EvaluationStatementsIT`, benchmark).
- [x] Placeholders ask for sample values.
- [x] `DELETE` is refused with a reason.
- [x] Editing the file removes the underlines at once.
- [x] Cancel works while the database is slow.
- [x] Stopping the database during an analysis gives a clear message, and the next one works.
- [x] Without HypoPG, suggestions are marked as not tested.
- [x] Benchmark refuses a normal database and works on the marked copy.
- [x] The QueryDoctor log shows no SQL and no password.
- [x] Closing VS Code ends the engine process.
- [x] From the report alone, the evidence and the reason why a candidate was not tested can be found (NFR-06). Decision
      of the author on 26 December: checked by AI models instead of an outside person (`usability-review.md`).

## 7. Release decision

On 22 December everything holds except the last line of section 6. Two full runs in a row from a fresh clone
passed, 832 tests each, before the cleanup of `cleanup-plan.md`.

Release when all of these hold:

1. Every automated suite passes twice in a row from a clean checkout.
2. The coverage targets are met.
3. P1 to P4 are fixed or decided.
4. No known bug that gives wrong advice, changes a user's database, leaks a secret or loses saved data.
5. The checklist is complete.
6. Smaller known problems are written in the README.

Not covered: connection poolers such as PgBouncer, RQ1 with human labels (`eval/README.md`), and a sort below a join, which
the rule for a sort under a `LIMIT` misses (found by RQ1, kept for a later version so that the rule is not fitted to the
test statements).

On 26 December version 0.1.0 was released with the last line of section 6 open: nobody outside the project was available
for the usability test. The README says so. The evaluation was repeated with this version. An AI model answered the questions of the
usability test afterwards (`usability-review.md`); that does not close the line.
Version 0.1.1 of the same day improves the wording of the report page and fixes two faults that rare test failures showed:

- A cancel that PostgreSQL delivered late could stop the removal of the benchmark index, so `querydoctor_benchmark` stayed
  on the benchmark database until the next benchmark. With 300 cancels each, the old code left it 6 times and the new code
  never.
- A request that met an engine that was just stopping showed "write after end" instead of a clear message.

The analysis is unchanged. All 838 tests passed twice in a row on the released code, and then the test of the installed package.

TPC-H and a second usability check, run after the release, showed a fault: in joins of tables of very different
size, the shortlist spends its tests on tiny tables, and the page then says "No new index is expected to help this
query" although better indexes were not tested (`eval/tpch/README.md`). Version 0.1.2 of the same day fixes both: the tables take
turns, the largest first, and the report says when possible indexes were not tested. All 848 tests passed twice in a row
on the released code, and then the test of the installed package.

If time runs short, cut in this order: PIT in T6, the evaluation module in T5, generated JSON in T3.
Do not cut T2, T4 or T7.
