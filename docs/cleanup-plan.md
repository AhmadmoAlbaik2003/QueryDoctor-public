# Cleanup plan

Makes the code easier to find your way in and to change. Written 22 December 2026.

## 1. What is wrong, and what is not

**Good already, and kept:** the engine's packages depend on each other in one direction without cycles,
the SQL-sending code is in one package only, and the tests cover the behavior well.

| # | Problem | Where |
|---|---|---|
| C1 | 39 files in one folder, although they belong to six topics | `engine/.../model` |
| C2 | One class does several jobs | see the table in section 3 |
| C3 | All files of the extension in one folder, commands next to page styles and storage | `extension/src` |
| C4 | The options of a command line are read, checked and carried out in one class | `Main`, `EvalMain` |
| C5 | The same settings are read in two places | `analyze.ts`, `benchmark.ts` |

## 2. Rules

1. **Behavior stays the same.** Messages, protocol, file formats and results do not change. A test may
   change its imports or the name of the class it calls, never what it expects.
2. **One job per class.** A class is split when its parts change for different reasons, not because it is
   long. No interface, base class or layer without a second user.
3. **Names of the report stay**, so that chapter 3 still fits the code: `AnalysisCoordinator`,
   `SqlFeatureExtractor`, `BeamSearchGenerator` and so on. New classes are parts taken out of them.
4. One commit per step, and only with all tests of the changed part passing. The whole suite runs at the end.

## 3. Steps

| Step | Change |
|---|---|
| R1 | Split `model` into `query`, `schema`, `plan`, `index`, `analysis` and `benchmark` |
| R2 | `parse`: take reading of names, tables and constants out of `SqlFeatureExtractor` |
| R3 | `core`: take one analysis, its clock and the judgement of a benchmark out of the coordinator classes |
| R4 | `rpc`: separate the messages, the running requests and the methods of `JsonRpcServer` |
| R5 | `candidate` and `db`: take the score and the wording out of `TableKeys`, and the safety checks out of `BenchmarkRunner` |
| R6 | `cli` and `eval`: separate reading the options from the commands, one class per command |
| R7 | Extension: folders by topic; split `profiles.ts` and `protocol.ts`; read the settings in one place |
| R8 | Put six small types inside the one type they describe; update the guides, run every suite, build and test the package |

## 4. Not changed, on purpose

- `DatabaseSession` is long, but all of it guards one session: time limit, cancel and clean-up. Split up,
  the safety rules would be spread over several files.
- Two classes of `eval` are in packages of the engine. This keeps the methods that send SQL, and the
  inner parts of the search, closed to all other code.
- The records in `model` stay one per file, as is usual in Java. Only types that describe a single other
  type are inside it, such as `Recommendation.Confidence`.

## 5. Result

All steps were done on 22 December. No test changed what it expects. All 832 tests pass, the
mutation score is 98% (97% before), and the installed package was tested again, also in a real window.

| | Before | After |
|---|---|---|
| Most files in one folder | 39 | 11 |
| Classes or modules over 250 lines | 8 | 2 |
| Longest | 412 lines | 317 lines |
| Source files | 96 | 116 |

There are more files than before, because the big classes were split. What makes them easy to find is the
folder and the name. The two that are still long are `TableKeys`, one connected piece of the algorithm in
Section 2.10.3, and `DatabaseSession` (see section 4).

| New class | Taken out of | Job |
|---|---|---|
| `TableScope`, `ConditionReader`, `Constants`, `SqlNodes` | `SqlFeatureExtractor` | Tables and columns; conditions; allowed constants; questions about one parser node |
| `AnalysisRun`, `AnalysisClock`, `SavedPlan` | `AnalysisCoordinator` | The steps of one analysis; its time limit and stage times; the plan of the user |
| `BenchmarkChoice`, `BenchmarkConfidence` | `BenchmarkFlow` | What to measure; what a measurement says |
| `EngineMethods`, `ActiveRequests`, `MessageWriter` | `JsonRpcServer` | What can be called; what runs now; replies |
| `KeyScore`, `CandidateFactory` | `TableKeys` | Equation 3.1; the candidate and its explanation |
| `BenchmarkTarget` | `BenchmarkRunner` | Whether a database may be used |
| `CommandLine` | `Main` | The options |
| `Options`, `Rq1Commands`, `Rq2Command`, `Rq3Command` | `EvalMain` | The options; one class per research question |

## 6. Later change, 26 December

The code was compared with every design figure of the report ([`design-map.md`](design-map.md)):

- The package `core` is now `coordinator`, because the report uses "Analysis core" for `parse`, `plan`, `candidate`
  and `rank`.
- Step R8 had put `EvidenceLevel`, `EvaluationStatus`, `EvidenceKind` and `FindingSeverity` inside other types. They have
  files of their own again, because Figure 3.11 draws them as separate types.
- `ArchitectureTest` and `ReportDesignTest` fail when the code moves away from the design.
