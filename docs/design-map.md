# From the report to the code

Where each element of the design figures (Section 3.6 and 3.7 of the project report) is in the code.
Two tests keep both together:

- [`ReportDesignTest`](../engine/src/test/java/com/querydoctor/ReportDesignTest.java): the classes of Figure 3.8 and the
  types, fields, methods and values of Figure 3.11 exist as drawn.
- [`ArchitectureTest`](../engine/src/test/java/com/querydoctor/ArchitectureTest.java): the analysis core does no input
  or output, only the Session Manager opens connections, everything goes through the Coordinator, and no two packages
  depend on each other in a circle.

Java paths start at `engine/src/main/java/com/querydoctor/`.

## Containers (Figures 3.6 and 3.7)

| Figure | Code |
|---|---|
| VS Code extension | `extension/src/` |
| Analysis engine | `engine/` |
| JSON-RPC 2.0 over stdio | `extension/src/engine/engine.ts` and package `rpc`, described in `engine/PROTOCOL.md` |
| Reads password [SecretStorage] | `extension/src/connections/profiles.ts` |
| Captures the selection and document version | `extension/src/commands/analyze.ts`, `chooseStatement.ts` |
| Shows diagnostics and the report | `extension/src/editor/results.ts`, `extension/src/pages/` |

## Components (Figure 3.8)

| Group | No. | Component | Class | Package |
|---|---|---|---|---|
| | | JSON-RPC Handler | `JsonRpcServer` | `rpc` |
| | | Coordinator | `AnalysisCoordinator` | `coordinator` |
| Analysis core | 1 | Feature Extractor | `SqlFeatureExtractor` | `parse` |
| | | SQL Parser | `SqlParserAdapter` | `parse` |
| | 2 | Static Analyzer | `StaticAnalyzer` | `parse` |
| | 5 | Plan Analyzer | `PlanDiagnosisEngine` | `plan` |
| | 6 | Candidate Generator | `IndexCandidateGenerator`, implemented by `BeamSearchGenerator` | `candidate` |
| | 7 | Candidate Pruner | `CandidatePruner` | `candidate` |
| | 9 | Ranker | `CandidateRanker` | `rank` |
| | 10 | Report Builder | `RecommendationExplainer` | `rank` |
| Database adapters | | Session Manager | `SessionManager`, which returns a `DatabaseSession` | `db` |
| | 3 | Metadata Reader | `CatalogReader` | `db` |
| | 4 | Plan Reader | `PlanReader` asks PostgreSQL; `ExecutionPlanParser` reads the JSON | `db`; `plan` |
| | 8 | HypoPG Evaluator | `HypotheticalIndexEvaluator` | `db` |
| | | Benchmark Evaluator | `BenchmarkRunner` | `db` |

The numbers are the order of the calls in `coordinator/AnalysisRun.java`, which holds the steps of one analysis for the
Coordinator, and of the values in `AnalysisStage`. All other classes are parts of these components, see
[`cleanup-plan.md`](cleanup-plan.md), section 5.

## Messages (Figures 3.10 and 3.15)

The figures shorten the arguments. Where the name or the way differs, the last column says why.

| Message | Code | Reason for a difference |
|---|---|---|
| 3.10, 3: `analyze(request)` | `AnalysisCoordinator.analyze` | |
| 3.10, 4: `extract(sql)` returns `QueryFeatures` | `SqlFeatureExtractor.extract` returns a `CheckedStatement` | It holds the features and the only text that may be sent to PostgreSQL |
| 3.10, 6: `check(features)` | `StaticAnalyzer.check` | |
| 3.10, 8: `open(profile)` | `SessionManager.open` | |
| 3.10, 10: `read(session, features)` | `CatalogReader.read` | |
| 3.10, 14: `baseline(session, query)` | `PlanReader.read` | The same method also reads the plans with a hypothetical index |
| 3.10, 18: `diagnose(plan)` | `PlanDiagnosisEngine.diagnose` | |
| 3.10, 20: `rank(candidates, evaluations)` | `CandidateRanker.rank(evaluations)` | Each evaluation holds its candidate |
| 3.10, 22: `build(findings, ...)` | `RecommendationExplainer.build` | |
| 3.10, 24 and 3.15, 19 to 21: `release(session)` | `DatabaseSession.close`, called by try-with-resources | Java then closes the session on every path, and nobody can forget it |
| 3.15, 1: `evaluate(shortlist, query, baseline)` | `HypotheticalIndexEvaluator.evaluate` | The baseline is planned again in the evaluator, as messages 8 and 9 show |
| 3.15, 2: `session(requestId)` | The session is an argument of `evaluate` | No list of open sessions is needed, so no request can get the session of another |

## Domain types (Figure 3.11)

Every type has a file with its name in `model/`: the request, the report and `AnalysisStatus` in `analysis`; candidates,
evaluations, recommendations, `EvidenceLevel` and `EvaluationStatus` in `index`; plans, findings, `EvidenceKind` and
`FindingSeverity` in `plan`; `QueryFeatures` in `query`; `SchemaMetadata` and `IndexKey` in `schema`. The records have a
few more fields than the figure, which shows only the central ones (Section 3.6.6).

## Behavior (Figures 3.9, 3.12, 3.13 and 3.14)

| Figure | Code |
|---|---|
| 3.9, whole diagram | `AnalysisRun.execute` and `analyze`; the exits are the catch blocks of `AnalysisRun.report` |
| 3.9, cancel request or deadline | `AnalysisControl`, `AnalysisClock` |
| 3.12, inner states | `AnalysisStage`: Validating is `VALIDATE`, Evaluating is `TEST_CANDIDATES`, Reporting is `REPORT`, Analyzing is the rest |
| 3.12, final states | `AnalysisStatus` |
| 3.12, malformed request | Answered with a JSON-RPC error by `JsonRpcServer` and `Params`, without a report |
| 3.13, stages 1 to 5 | As in Figure 3.8 |
| 3.13, stage 6 (workload) | Not implemented, future work (FR-11) |
| 3.13, separate request (UC-06) | `BenchmarkFlow`, `BenchmarkRunner`, `BenchmarkConfidence` |
| 3.14, up to the beam search | `TableKeys` (kinds of conditions, required patterns, canonical form), `BeamSearchGenerator` |
| 3.14, coverage, score, budget | `CandidatePruner`, `KeyScore` |
| 3.14, reason of a dropped candidate | `DroppedCandidate` |
