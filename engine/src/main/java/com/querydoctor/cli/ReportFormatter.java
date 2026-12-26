package com.querydoctor.cli;

import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.benchmark.BenchmarkMeasurement;
import com.querydoctor.model.benchmark.BenchmarkReport;
import com.querydoctor.model.benchmark.BenchmarkResult;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.DroppedCandidate;
import com.querydoctor.model.index.EvidenceLevel;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.model.plan.EvidenceKind;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.query.TextRange;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

/** Writes a report as plain text for the terminal. */
final class ReportFormatter {

    private final StringBuilder text = new StringBuilder();
    private final AnalysisReport report;
    private final String sql;

    private ReportFormatter(AnalysisReport report) {
        this.report = report;
        this.sql = report.request().sql();
    }

    static String format(AnalysisReport report) {
        return new ReportFormatter(report).format();
    }

    /** The benchmark results, then the analysis that chose the indexes. */
    static String format(BenchmarkReport report) {
        StringBuilder text = new StringBuilder();
        String nl = System.lineSeparator();
        text.append("QueryDoctor benchmark: ").append(report.status()).append(nl);
        report.problem().ifPresent(p -> text.append("  ").append(p.message()).append(nl));
        double noise = report.request().analysis().options().noiseThreshold();
        for (BenchmarkResult result : report.results()) {
            BenchmarkMeasurement m = result.measurement();
            Recommendation r = result.recommendation();
            text.append(nl).append("  ").append(r.candidate().toDdl()).append(";").append(nl);
            text.append(String.format(Locale.ROOT,
                    "      Without: median %.3f ms, IQR %.3f-%.3f ms (%d runs)%n"
                            + "      With:    median %.3f ms, IQR %.3f-%.3f ms, %s %s%n"
                            + "      Planner cost %,.2f -> %,.2f, index %s, size %,.1f MB, %d rows%n",
                    m.without().medianMillis(), m.without().lowerQuartileMillis(), m.without().upperQuartileMillis(),
                    m.without().runs(), m.with().medianMillis(), m.with().lowerQuartileMillis(),
                    m.with().upperQuartileMillis(), percent(Math.abs(m.measuredReduction())),
                    m.measuredReduction() < 0 ? "slower" : "faster", m.costWithout(), m.costWith(),
                    m.indexUsed() ? "used" : "NOT used", m.sizeBytes() / 1048576.0, m.rows()));
            // Empty when HypoPG made no usable prediction.
            result.directionAgrees(noise).ifPresent(agrees -> text.append(String.format(Locale.ROOT,
                    "      HypoPG predicted %s lower cost; direction %s%n",
                    percent(result.predicted().orElseThrow().reduction().orElseThrow()), agrees ? "agrees" : "differs")));
            text.append("      Evidence ").append(r.evidenceLevel()).append(", confidence ").append(r.confidence())
                    .append(nl);
            r.warnings().forEach(w -> text.append("      ! ").append(w).append(nl));
        }
        if (!report.limitations().isEmpty()) {
            text.append(nl).append("Keep in mind").append(nl);
            report.limitations().forEach(l -> text.append("  - ").append(l).append(nl));
        }
        text.append(nl).append(String.format(Locale.ROOT, "%,d ms in all%n", report.elapsed().toMillis()));
        report.analysis().ifPresent(a -> text.append(nl).append("Analysis on the benchmark database").append(nl)
                .append(format(a)));
        return text.toString();
    }

    private String format() {
        line("QueryDoctor report: %s", report.status());
        report.problem().ifPresent(problem -> {
            line("  %s", problem.message());
            problem.source().ifPresent(source -> line("  at %s", excerpt(source)));
        });
        report.database().ifPresent(db -> line("PostgreSQL %s, %s", db.serverVersion(),
                db.hypoPgVersion().map(v -> "HypoPG " + v).orElse("HypoPG not installed")));
        report.baseline().ifPresent(plan -> line("%s plan: total cost %,.2f",
                plan.evidenceKind() == EvidenceKind.MEASURED ? "Measured" : "Estimated", plan.root().totalCost()));

        if (report.baseline().isPresent() || !report.findings().isEmpty()) {
            heading("Findings");
            report.findings().forEach(this::finding);
            if (report.findings().isEmpty()) {
                line("  No problem found.");
            }
        }
        if (report.baseline().isPresent() && report.problem().isEmpty()) {
            recommendations();
        }
        if (!report.dropped().isEmpty()) {
            heading("Not recommended");
            for (DroppedCandidate candidate : report.dropped()) {
                line("  %s %s", candidate.candidate().relationName(), candidate.candidate().keyList());
                line("      %s", candidate.detail());
            }
        }
        if (!report.limitations().isEmpty()) {
            heading("Keep in mind");
            report.limitations().forEach(limitation -> line("  - %s", limitation));
        }
        line("");
        line("%d planner calls, %,d ms", report.metrics().plannerCalls(),
                report.metrics().stageTimes().values().stream().mapToLong(Duration::toMillis).sum());
        return text.toString();
    }

    private void finding(PlanFinding finding) {
        line("  [%s] %s%s", finding.severity(), finding.ruleId(),
                finding.nodePath().map(path -> " at " + path).orElse(""));
        line("      %s", finding.evidence());
        finding.sources().forEach(source -> line("      %s", excerpt(source)));
    }

    private void recommendations() {
        List<Recommendation> tested = report.recommendations().stream()
                .filter(r -> r.evidenceLevel() != EvidenceLevel.E1_HEURISTIC).toList();
        List<Recommendation> untested = report.recommendations().stream()
                .filter(r -> r.evidenceLevel() == EvidenceLevel.E1_HEURISTIC).toList();
        if (tested.isEmpty() && untested.isEmpty()) {
            heading("Suggested indexes");
            long left = report.dropped().stream().filter(DroppedCandidate::leftUntested).count();
            line(left == 0 ? "  None. No new index is expected to help this statement."
                    : "  None of the tested indexes is expected to help. Never tested: " + left
                            + ". Use --budget to test more.");
        }
        if (!tested.isEmpty()) {
            heading("Suggested indexes, tested with HypoPG, best first");
            tested.forEach(this::recommendation);
        }
        if (!untested.isEmpty()) {
            heading("Possible indexes, NOT tested");
            untested.forEach(this::recommendation);
        }
    }

    private void recommendation(Recommendation recommendation) {
        line("  %s;", recommendation.candidate().toDdl());
        recommendation.evaluation().filter(e -> e.reduction().isPresent()).ifPresent(this::gain);
        line("      Evidence %s, confidence %s", recommendation.evidenceLevel(), recommendation.confidence());
        line("      Why: %s", recommendation.candidate().rationale());
        recommendation.warnings().forEach(warning -> line("      ! %s", warning));
        line("");
    }

    /** Rounded, but never to "all" or "nothing" when that is not true. */
    static String percent(double share) {
        String text = String.format(Locale.ROOT, "%.1f%%", 100 * share);
        if (share < 1 && text.equals("100.0%")) {
            return "over 99.9%";
        }
        return share > 0 && text.equals("0.0%") ? "under 0.1%" : text;
    }

    private void gain(CandidateEvaluation evaluation) {
        line("      Cost %,.2f -> %,.2f (%s lower)%s", evaluation.baselineRootCost().orElseThrow(),
                evaluation.candidateRootCost().orElseThrow(), percent(evaluation.reduction().orElseThrow()),
                evaluation.estimatedSizeBytes().map(b -> String.format(Locale.ROOT,
                        ", estimated size %,.1f MB", b / 1048576.0)).orElse(""));
    }

    /** The line number and the SQL text behind a finding. */
    private String excerpt(TextRange range) {
        long line = sql.substring(0, range.start()).chars().filter(c -> c == '\n').count() + 1;
        return "line " + line + ": " + sql.substring(range.start(), range.end()).replaceAll("\\s+", " ");
    }

    private void heading(String title) {
        line("");
        line("%s", title);
    }

    private void line(String format, Object... arguments) {
        text.append(String.format(Locale.ROOT, format, arguments)).append(System.lineSeparator());
    }
}
