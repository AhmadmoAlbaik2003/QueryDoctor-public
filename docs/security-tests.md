# Security and reliability tests (Table 3.12)

Each risk of Table 3.12 with the tests that show its control works. Engine tests run with
`mvn verify -Pintegration`, extension tests with `npm test` in `extension/`
(see its README).

| Risk | Control | Tests |
|---|---|---|
| Unintended execution or DDL | Admission checks, plan-only mode, read-only session, approved objects | `SqlFeatureExtractorTest.unsupportedStatementsAreRejectedWithAReason` (batches, DML, CTEs, locking, functions); `DatabaseIT.objectsOutsideTheScopeAreRejected`; `DatabaseIT.aSessionCannotWriteEvenWithTheRights`; `DatabaseIT.textInTheSqlIsNeverTakenForSyntax`; the 12 statements of `eval/unsupported/` (all UNSUPPORTED) |
| Leak of credentials or SQL | SecretStorage, redacted logs, private process channel | `EngineProcessIT.secretsStayOutOfTheLogAndTheProcessList`; `DomainRecordsTest.sqlAndValuesStayOutOfLogText`; `DatabaseIT.connectionProblemsAreClearAndLeakNothing` and `planningErrorsAreClearAndLeakNothing`; remote server identity: `EncryptionIT` (all 3 tests); extension: "adds a connection, tests it and keeps the password out of every file", "answers without a database, reports stages and logs nothing private" |
| Malformed or very large input | Limits on message size (8 MiB), plan depth (100), active requests (4) and time | `JsonRpcServerTest.anOversizedMessageIsSkipped` and the MAX_ACTIVE test; `ExecutionPlanParserTest.deepAndLargePlansAreRefusedInsteadOfCrashing`; `DatabaseIT.theTimeLimitCoversTheWholeSession`; `EngineProcessIT.aBlockedDatabaseRunsIntoTheDeadline`; `BenchmarkRunnerTest.aResultThatDoesNotFitInMemoryIsNamed`; `JsonRpcServerTest.brokenMessagesGetAnErrorAndTheNextOneWorks`; extension: "refuses a saved plan that is too large, and keeps working" |
| Session contamination | One session per request, backend check, reset after every trial, close on doubt | `EvaluatorIT.aFailureRightAfterCreatingAnIndexLeavesNothingForTheNextRequest`; `EvaluatorIT.everyTrialStandsAloneAndBuildsNothing`; `HypotheticalIndexEvaluatorTest.aTrialOnAnotherServerProcessDoesNotCount`; `DatabaseIT.closingASessionEndsItsServerProcess`; `EngineProcessIT.aKilledEngineLeavesNoSessionAndANewOneWorks` |
| Stale report or engine failure | Version check, final-state guard, restart on demand | `JsonRpcServerTest.initializeChecksTheVersion`; `AnalysisIT.cancelWorksInEveryStage`; extension: "never marks text that changed during the analysis", "cancels at once, ignores the late reply and can run again", "reports a killed engine, leaves no old marks and starts a new engine", "uses one process and starts a new one after a crash" |
| Wrong benchmark target | Database mark with test ID, owner role, no superuser | `BenchmarkIT.refusesADatabaseWithoutTheMark`, `refusesAnotherBenchmarkId`, `refusesAnIdThatCouldNotBeAMark`, `refusesAUserThatDoesNotOwnTheDatabase`, `refusesASuperuser`; `BenchmarkRunnerTest` (nothing is changed before a refusal, a second benchmark, a standby); `BenchmarkIT.cancelDuringTheRunsStillDropsTheIndex`, `aConnectionLostBetweenTwoIndexesKeepsTheFirstResultAndNoIndex` and `removesAnIndexLeftByAStoppedBenchmark` |

Found while writing this: a rollback does not remove a hypothetical index, so the engine resets
HypoPG explicitly before each trial and when a session closes (`DatabaseSession.close`).

Not tested: a connection pooler such as PgBouncer that reuses one server process for several
requests; the extension on macOS and Linux.
