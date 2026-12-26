package com.querydoctor.model;

import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisProblem;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStage;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.analysis.RunMetrics;
import com.querydoctor.model.benchmark.BenchmarkMeasurement;
import com.querydoctor.model.benchmark.BenchmarkMeasurement.Timing;
import com.querydoctor.model.benchmark.BenchmarkReport;
import com.querydoctor.model.benchmark.BenchmarkRequest;
import com.querydoctor.model.benchmark.BenchmarkResult;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.DroppedCandidate;
import com.querydoctor.model.index.DroppedCandidate.Reason;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.index.EvidenceLevel;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.model.index.Recommendation.Confidence;
import com.querydoctor.model.plan.EvidenceKind;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.plan.FindingSeverity;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.plan.PlanNode;
import com.querydoctor.model.query.TextRange;
import com.querydoctor.model.schema.DatabaseInfo;
import com.querydoctor.model.schema.IndexKey;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Finished reports with known values, for the tests of everything that shows or sends a report. */
public final class SampleReports {

    public static final String SQL = """
            SELECT id
            FROM orders
            WHERE customer_id = 128
              AND status = 'PAID'
            ORDER BY created_at DESC
            LIMIT 20""";

    /** Tested: cost 2,743.43 to 35.09. */
    public static final IndexCandidate BEST = candidate("Equality first, then the order.",
            IndexKey.column("customer_id", false), IndexKey.column("status", false),
            IndexKey.column("created_at", true));
    public static final IndexCandidate UNTESTED =
            candidate("Finds the rows of one customer.", IndexKey.column("customer_id", false));
    public static final IndexCandidate DROPPED =
            candidate("Finds the rows of one status.", IndexKey.column("status", false));

    private SampleReports() {
    }

    public static IndexCandidate candidate(String rationale, IndexKey... keys) {
        return new IndexCandidate(16_384, "orders", "btree", List.of(keys), List.of(), Optional.empty(),
                List.of(keys).toString(), rationale);
    }

    public static CandidateEvaluation trial(IndexCandidate candidate, double cost) {
        return new CandidateEvaluation(candidate, EvaluationStatus.EVALUATED,
                Optional.of(2743.43), Optional.of(cost), Optional.of(4_943_052L), true);
    }

    public static AnalysisRequest request() {
        return new AnalysisRequest("r1", SQL, List.of(), "p", 7, Optional.empty(), AnalysisOptions.DEFAULTS);
    }

    public static Recommendation tested() {
        return new Recommendation(BEST, Optional.of(trial(BEST, 35.09)), EvidenceLevel.E2_HYPOTHETICAL,
                Confidence.MEDIUM, List.of("Updates will become slower."));
    }

    public static Recommendation untested() {
        return new Recommendation(UNTESTED,
                Optional.of(CandidateEvaluation.notEvaluated(UNTESTED, EvaluationStatus.FAILED)),
                EvidenceLevel.E1_HEURISTIC, Confidence.LOW, List.of());
    }

    /** Has every kind of content that a report without a problem can have. */
    public static AnalysisReport completed() {
        PlanNode scan = new PlanNode("Index Scan", Optional.of("orders"), Optional.of("orders"),
                Optional.of("orders_pkey"), 0.42, 2700.5, 2194, Optional.of(2201.5), Optional.of(3.0),
                true, false, 0, List.of(), List.of());
        PlanNode limit = new PlanNode("Limit", Optional.empty(), Optional.empty(), Optional.empty(), 2743.38, 2743.43,
                20, Optional.empty(), Optional.empty(), false, false, 0, List.of(), List.of(scan));
        List<PlanFinding> findings = List.of(
                new PlanFinding("SortUnderLimit", Optional.of("Limit/Sort"), "Sorts 2,194 rows to keep 20.",
                        FindingSeverity.WARNING, List.of(range("ORDER BY created_at DESC"))),
                new PlanFinding("NotEqualCondition", Optional.empty(), "Shown over two lines.",
                        FindingSeverity.INFO, List.of(range("customer_id = 128\n  AND status = 'PAID'"))));
        return new AnalysisReport(request(), AnalysisStatus.COMPLETED, Optional.empty(),
                Optional.of(new DatabaseInfo("18.7", Optional.of("1.4.6"))),
                Optional.of(new ExecutionPlan("18.7", EvidenceKind.MEASURED, limit)), findings,
                List.of(tested(), untested()),
                List.of(new DroppedCandidate(DROPPED, Reason.NO_SHOWN_BENEFIT, "The gain is too small.",
                        Optional.of(trial(DROPPED, 2740)))),
                List.of("Costs are planner estimates, not run times."),
                new RunMetrics(Map.of(AnalysisStage.VALIDATE, Duration.ofNanos(1_500_000),
                        AnalysisStage.TEST_CANDIDATES, Duration.ofMillis(1_234)), 5));
    }

    /** A report that ended early, with nothing but the reason. */
    public static AnalysisReport ended(AnalysisStatus status, String message, Optional<TextRange> source) {
        return new AnalysisReport(request(), status, Optional.of(new AnalysisProblem(message, source)),
                Optional.empty(), Optional.empty(), List.of(), List.of(), List.of(), List.of(),
                new RunMetrics(Map.of(), 0));
    }

    /** The same report with another status and a problem. */
    public static AnalysisReport with(AnalysisReport r, AnalysisStatus status, AnalysisProblem problem) {
        return new AnalysisReport(r.request(), status, Optional.of(problem), r.database(), r.baseline(), r.findings(),
                r.recommendations(), r.dropped(), r.limitations(), r.metrics());
    }

    /** The same report with other suggestions. */
    public static AnalysisReport suggesting(AnalysisReport r, Recommendation... recommendations) {
        return new AnalysisReport(r.request(), r.status(), r.problem(), r.database(), r.baseline(), r.findings(),
                List.of(recommendations), r.dropped(), r.limitations(), r.metrics());
    }

    public static BenchmarkRequest benchmarkRequest() {
        return new BenchmarkRequest(request(), "it-test", 30, 3, List.of(), Duration.ofMinutes(10));
    }

    /** @param with the median time with the index; without it, the median is 20 ms */
    public static BenchmarkResult measured(double with, boolean used, Optional<CandidateEvaluation> predicted) {
        Recommendation recommendation = new Recommendation(BEST, predicted, EvidenceLevel.E3_BENCHMARKED,
                Confidence.HIGH, List.of("Measured on the benchmark database."));
        return new BenchmarkResult(recommendation, predicted, new BenchmarkMeasurement(BEST,
                new Timing(30, 20, 19.5, 21.25), new Timing(30, with, with - 0.5, with + 0.5),
                2743.43, 36.5, used, 4_943_052, 20));
    }

    public static BenchmarkReport benchmark(BenchmarkResult... results) {
        return new BenchmarkReport(benchmarkRequest(), AnalysisStatus.COMPLETED, Optional.empty(),
                Optional.of(completed()), List.of(results), List.of("One index was not measured."),
                Duration.ofMillis(41_500));
    }

    /** Refused before anything was analyzed. */
    public static BenchmarkReport refused() {
        return new BenchmarkReport(benchmarkRequest(), AnalysisStatus.FAILED,
                Optional.of(new AnalysisProblem("Not a benchmark database.", Optional.empty())),
                Optional.empty(), List.of(), List.of(), Duration.ofMillis(3));
    }

    public static TextRange range(String part) {
        int start = SQL.indexOf(part);
        return new TextRange(start, start + part.length());
    }
}
