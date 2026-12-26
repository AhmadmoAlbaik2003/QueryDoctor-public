package com.querydoctor.cli;

import static com.querydoctor.model.SampleReports.benchmark;
import static com.querydoctor.model.SampleReports.completed;
import static com.querydoctor.model.SampleReports.measured;
import static com.querydoctor.model.SampleReports.suggesting;
import static com.querydoctor.model.SampleReports.tested;
import static com.querydoctor.model.SampleReports.untested;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.model.SampleReports;
import com.querydoctor.model.analysis.AnalysisProblem;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.benchmark.BenchmarkReport;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.DroppedCandidate;
import com.querydoctor.model.index.DroppedCandidate.Reason;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.plan.EvidenceKind;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.schema.DatabaseInfo;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ReportFormatterTest {

    private static String text(AnalysisReport report) {
        return ReportFormatter.format(report).replace("\r\n", "\n");
    }

    private static String text(BenchmarkReport report) {
        return ReportFormatter.format(report).replace("\r\n", "\n");
    }

    private static void assertContains(String text, String... parts) {
        for (String part : parts) {
            assertTrue(text.contains(part), () -> "missing: " + part + "\nin:\n" + text);
        }
    }

    @Test
    void aCompletedReport() {
        assertEquals("""
                QueryDoctor report: COMPLETED
                PostgreSQL 18.7, HypoPG 1.4.6
                Measured plan: total cost 2,743.43

                Findings
                  [WARNING] SortUnderLimit at Limit/Sort
                      Sorts 2,194 rows to keep 20.
                      line 5: ORDER BY created_at DESC
                  [INFO] NotEqualCondition
                      Shown over two lines.
                      line 3: customer_id = 128 AND status = 'PAID'

                Suggested indexes, tested with HypoPG, best first
                  CREATE INDEX ON orders (customer_id, status, created_at DESC);
                      Cost 2,743.43 -> 35.09 (98.7% lower), estimated size 4.7 MB
                      Evidence E2_HYPOTHETICAL, confidence MEDIUM
                      Why: Equality first, then the order.
                      ! Updates will become slower.


                Possible indexes, NOT tested
                  CREATE INDEX ON orders (customer_id);
                      Evidence E1_HEURISTIC, confidence LOW
                      Why: Finds the rows of one customer.


                Not recommended
                  orders (status)
                      The gain is too small.

                Keep in mind
                  - Costs are planner estimates, not run times.

                5 planner calls, 1,235 ms
                """, text(completed()));
    }

    @Test
    void testedAndUntestedIndexesAreKeptApart() {
        String onlyTested = text(suggesting(completed(), tested()));
        assertContains(onlyTested, "tested with HypoPG");
        assertFalse(onlyTested.contains("NOT tested"));

        String onlyUntested = text(suggesting(completed(), untested()));
        assertContains(onlyUntested, "NOT tested");
        assertFalse(onlyUntested.contains("tested with HypoPG") || onlyUntested.contains("lower)"), onlyUntested);
    }

    @Test
    void nothingToSuggestIsSaid() {
        assertContains(text(suggesting(completed())), "None. No new index is expected to help this statement.");
    }

    @Test
    void indexesThatWereNeverTestedAreNotRuledOut() {
        AnalysisReport some = suggesting(completed());
        DroppedCandidate drop = completed().dropped().get(0);
        DroppedCandidate left = new DroppedCandidate(drop.candidate(), Reason.BUDGET, "Not tested.");
        AnalysisReport report = new AnalysisReport(some.request(), some.status(), some.problem(), some.database(),
                some.baseline(), some.findings(), some.recommendations(), List.of(left), some.limitations(),
                some.metrics());
        assertContains(text(report), "None of the tested indexes is expected to help. Never tested: 1.");
    }

    @Test
    void anUnsupportedStatementShowsTheReasonAndThePlace() {
        assertEquals("""
                QueryDoctor report: UNSUPPORTED
                  Not a plain column.
                  at line 4: status = 'PAID'

                0 planner calls, 0 ms
                """, text(SampleReports.ended(AnalysisStatus.UNSUPPORTED, "Not a plain column.",
                Optional.of(SampleReports.range("status = 'PAID'")))));
    }

    @Test
    void aProblemWithAPlanKeepsTheFindingsButPromisesNothing() {
        String text = text(SampleReports.with(completed(), AnalysisStatus.PARTIAL,
                new AnalysisProblem("The connection was lost.", Optional.empty())));
        assertContains(text, "PARTIAL\n  The connection was lost.\n", "SortUnderLimit");
        assertFalse(text.contains("Suggested indexes") || text.contains("CREATE INDEX"), text);
        assertFalse(text.contains("\n  at "), text);
    }

    @Test
    void anEstimatedPlanWithoutFindingsAndHypoPg() {
        AnalysisReport r = completed();
        String text = text(new AnalysisReport(r.request(), r.status(), r.problem(),
                Optional.of(new DatabaseInfo("18.7", Optional.empty())),
                r.baseline().map(p -> new ExecutionPlan("18.7", EvidenceKind.ESTIMATED, p.root())),
                List.of(), List.of(), List.of(), List.of(), r.metrics()));
        assertContains(text, "PostgreSQL 18.7, HypoPG not installed", "Estimated plan: total cost 2,743.43",
                "Findings\n  No problem found.");
        assertFalse(text.contains("Not recommended") || text.contains("Keep in mind"), text);
    }

    @Test
    void theTextDoesNotDependOnTheLanguageOfTheComputer() {
        Locale before = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY); // Writes 2.743,43.
            assertContains(text(completed()), "2,743.43 -> 35.09 (98.7% lower)", "4.7 MB");
            assertContains(text(benchmark(measured(1.0, true, Optional.empty()))), "median 20.000 ms");
        } finally {
            Locale.setDefault(before);
        }
    }

    @Test
    void aPercentSignInATextIsNotAFormat() {
        String message = "100%d of %s%n and 50%";
        assertContains(text(SampleReports.ended(AnalysisStatus.FAILED, message, Optional.empty())), message);
    }

    // ---- Benchmark ----

    @Test
    void aBenchmark() {
        String text = text(benchmark(measured(1.0, true, tested().evaluation())));
        assertTrue(text.startsWith("""
                QueryDoctor benchmark: COMPLETED

                  CREATE INDEX ON orders (customer_id, status, created_at DESC);
                      Without: median 20.000 ms, IQR 19.500-21.250 ms (30 runs)
                      With:    median 1.000 ms, IQR 0.500-1.500 ms, 95.0% faster
                      Planner cost 2,743.43 -> 36.50, index used, size 4.7 MB, 20 rows
                      HypoPG predicted 98.7% lower cost; direction agrees
                      Evidence E3_BENCHMARKED, confidence HIGH
                      ! Measured on the benchmark database.

                Keep in mind
                  - One index was not measured.

                41,500 ms in all

                Analysis on the benchmark database
                QueryDoctor report: COMPLETED
                """), text);
    }

    @Test
    void aBenchmarkThatDisagreesWithThePrediction() {
        assertContains(text(benchmark(measured(25.0, false, tested().evaluation()))),
                "25.0% slower", "index NOT used", "HypoPG predicted 98.7% lower cost; direction differs");
    }

    @Test
    void aBenchmarkWithoutAUsablePredictionClaimsNone() {
        CandidateEvaluation free = new CandidateEvaluation(SampleReports.BEST, EvaluationStatus.EVALUATED,
                Optional.of(0.0), Optional.of(0.0), Optional.empty(), true);
        for (Optional<CandidateEvaluation> prediction
                : List.of(Optional.<CandidateEvaluation>empty(), Optional.of(free))) {
            String text = text(benchmark(measured(1.0, true, prediction)));
            assertFalse(text.contains("predicted"), text);
        }
    }

    @Test
    void aRefusedBenchmark() {
        assertEquals("""
                QueryDoctor benchmark: FAILED
                  Not a benchmark database.

                3 ms in all
                """, text(SampleReports.refused()));
    }
}
