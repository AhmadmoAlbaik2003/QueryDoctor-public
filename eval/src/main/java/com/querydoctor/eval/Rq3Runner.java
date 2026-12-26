package com.querydoctor.eval;

import com.querydoctor.coordinator.AnalysisControl;
import com.querydoctor.coordinator.AnalysisCoordinator;
import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.benchmark.BenchmarkMeasurement;
import com.querydoctor.model.benchmark.BenchmarkReport;
import com.querydoctor.model.benchmark.BenchmarkRequest;
import com.querydoctor.model.benchmark.BenchmarkResult;
import com.querydoctor.model.index.IndexCandidate;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * RQ3 (Table 3.13): every recommended index of every statement is built as a real index on the
 * benchmark database and timed; then the predicted and measured changes are compared.
 */
final class Rq3Runner {

    private static final Duration TIME = Duration.ofMinutes(30);

    /**
     * One measured index. Reductions are relative: 0.9 means 90% lower cost or time, below 0 higher.
     *
     * @param predictedReduction HypoPG cost reduction, NaN when there was no trial
     * @param realCostReduction  planner cost reduction with the real index
     * @param slowdown           measured slower by more than ε
     * @param clearSlowdown      slower, and the middle halves of the timings do not overlap
     */
    record Result(String statement, String index, double predictedReduction, double realCostReduction,
            double measuredReduction, double medianWithoutMs, double iqrWithoutMs, double medianWithMs,
            double iqrWithMs, boolean indexUsed, Optional<Boolean> directionAgrees, boolean slowdown,
            boolean clearSlowdown, String confidence) {

        static final List<String> HEADER = List.of("statement", "index", "predicted_reduction",
                "real_cost_reduction", "measured_reduction", "median_without_ms", "iqr_without_ms",
                "median_with_ms", "iqr_with_ms", "index_used", "direction_agrees", "slowdown", "clear_slowdown",
                "confidence");

        List<?> line() {
            return List.of(statement, index, predictedReduction, realCostReduction, measuredReduction,
                    medianWithoutMs, iqrWithoutMs, medianWithMs, iqrWithMs, indexUsed,
                    directionAgrees.map(String::valueOf).orElse(""), slowdown, clearSlowdown, confidence);
        }
    }

    /** A statement whose benchmark did not complete. */
    record Problem(String statement, String status, String message) {
    }

    /**
     * Over all indexes with a prediction.
     *
     * @param spearman rank correlation of predicted cost reduction and measured time reduction
     */
    record Summary(int measured, int withPrediction, int agree, double spearman, int slowdowns,
            int clearSlowdowns, int notUsed) {

        static final List<String> HEADER = List.of("measured", "with_prediction", "direction_agrees",
                "agreement_share", "spearman", "slowdowns", "clear_slowdowns", "index_not_used");

        double agreementShare() {
            return withPrediction == 0 ? Double.NaN : (double) agree / withPrediction;
        }

        List<?> line() {
            return List.of(measured, withPrediction, agree, agreementShare(), spearman, slowdowns, clearSlowdowns,
                    notUsed);
        }
    }

    private final int runs;
    private final double noise = AnalysisOptions.DEFAULTS.noiseThreshold();
    private final List<Result> results = new ArrayList<>();
    private final List<Problem> problems = new ArrayList<>();

    Rq3Runner(int runs) {
        this.runs = runs;
    }

    List<Result> results() {
        return results;
    }

    List<Problem> problems() {
        return problems;
    }

    /** @param log one line per statement, because a full run takes a while */
    void run(List<Path> files, ConnectionProfile profile, String benchmarkId, PrintStream log) throws IOException {
        for (Path file : files) {
            String id = FindingsCollector.id(file);
            AnalysisRequest analysis = new AnalysisRequest("rq3-" + id, Files.readString(file), List.of(),
                    profile.id(), 0, Optional.empty(), AnalysisOptions.DEFAULTS);
            BenchmarkRequest request = new BenchmarkRequest(analysis, benchmarkId, runs,
                    BenchmarkRequest.DEFAULT_WARMUPS, List.of(), TIME);
            BenchmarkReport report = new AnalysisCoordinator().benchmark(request, profile,
                    new AnalysisControl(stage -> { }), (done, total) -> { });
            report.results().forEach(result -> results.add(result(id, result)));
            boolean leftover = report.limitations().stream().anyMatch(l -> l.contains("could not be removed"));
            if (report.status() != AnalysisStatus.COMPLETED || leftover) {
                problems.add(new Problem(id, report.status().name(),
                        report.problem().map(p -> p.message()).orElse(String.join(" ", report.limitations()))));
            }
            log.printf(Locale.ROOT, "%s %s, %d indexes, %.1f s%n", id, report.status(), report.results().size(),
                    report.elapsed().toMillis() / 1000.0);
        }
    }

    private Result result(String statement, BenchmarkResult result) {
        BenchmarkMeasurement m = result.measurement();
        IndexCandidate candidate = m.candidate();
        double predicted = result.predicted().flatMap(p -> p.reduction().isPresent()
                ? Optional.of(p.reduction().getAsDouble()) : Optional.empty()).orElse(Double.NaN);
        double realCost = m.costWithout() <= 0 ? Double.NaN : (m.costWithout() - m.costWith()) / m.costWithout();
        boolean slower = m.measuredReduction() < -noise;
        return new Result(statement, candidate.relationName() + " " + candidate.keyList(), predicted, realCost,
                m.measuredReduction(), m.without().medianMillis(), m.without().iqrMillis(), m.with().medianMillis(),
                m.with().iqrMillis(), m.indexUsed(), result.directionAgrees(noise), slower,
                slower && m.separated(), result.recommendation().confidence().name());
    }

    static Summary summarize(List<Result> results) {
        List<Result> predicted = results.stream().filter(r -> !Double.isNaN(r.predictedReduction())).toList();
        int agree = (int) predicted.stream().filter(r -> r.directionAgrees().orElse(false)).count();
        double spearman = spearman(predicted.stream().mapToDouble(Result::predictedReduction).toArray(),
                predicted.stream().mapToDouble(Result::measuredReduction).toArray());
        return new Summary(results.size(), predicted.size(), agree, spearman,
                (int) results.stream().filter(Result::slowdown).count(),
                (int) results.stream().filter(Result::clearSlowdown).count(),
                (int) results.stream().filter(r -> !r.indexUsed()).count());
    }

    /** Spearman's rank correlation; tied values share their average rank. NaN when it is not defined. */
    static double spearman(double[] x, double[] y) {
        if (x.length != y.length) {
            throw new IllegalArgumentException("both lists need the same length");
        }
        if (x.length < 2) {
            return Double.NaN;
        }
        return pearson(ranks(x), ranks(y));
    }

    static double[] ranks(double[] values) {
        Integer[] order = new Integer[values.length];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Double.compare(values[a], values[b]));
        double[] ranks = new double[values.length];
        for (int start = 0; start < order.length;) {
            int end = start;
            while (end + 1 < order.length && Double.compare(values[order[end + 1]], values[order[start]]) == 0) {
                end++;
            }
            double rank = (start + end) / 2.0 + 1;
            for (int i = start; i <= end; i++) {
                ranks[order[i]] = rank;
            }
            start = end + 1;
        }
        return ranks;
    }

    private static double pearson(double[] x, double[] y) {
        double mx = Arrays.stream(x).average().orElseThrow();
        double my = Arrays.stream(y).average().orElseThrow();
        double sxy = 0;
        double sxx = 0;
        double syy = 0;
        for (int i = 0; i < x.length; i++) {
            sxy += (x[i] - mx) * (y[i] - my);
            sxx += (x[i] - mx) * (x[i] - mx);
            syy += (y[i] - my) * (y[i] - my);
        }
        return sxx == 0 || syy == 0 ? Double.NaN : sxy / Math.sqrt(sxx * syy);
    }
}
