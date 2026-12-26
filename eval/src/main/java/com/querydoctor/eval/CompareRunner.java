package com.querydoctor.eval;

import com.querydoctor.coordinator.AnalysisControl;
import com.querydoctor.coordinator.AnalysisCoordinator;
import com.querydoctor.db.AdvisedIndex;
import com.querydoctor.db.BenchmarkTarget;
import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.db.DatabaseException;
import com.querydoctor.db.DatabaseSession;
import com.querydoctor.db.IndexSetTester;
import com.querydoctor.db.IndexSetTester.Measured;
import com.querydoctor.db.SessionManager;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.benchmark.BenchmarkMeasurement.Timing;
import com.querydoctor.model.benchmark.BenchmarkRequest;
import com.querydoctor.model.index.IndexCandidate;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Compares the advice of QueryDoctor with that of other tools, by the rules in {@code eval/rivals/README.md}. */
final class CompareRunner {

    static final String QUERYDOCTOR = "querydoctor";
    static final List<String> RIVALS = List.of("index_advisor", "dexter");

    private static final Duration TIME = Duration.ofMinutes(60);
    /** Two medians count as equal within this share or this time. */
    private static final double EQUAL_SHARE = 0.10;
    private static final double EQUAL_MILLIS = 0.1;

    /**
     * One tool on one statement. Values that were not measured are NaN.
     *
     * @param shareOfBest estimated reduction over that of the best single index
     */
    record Result(String statement, String tool, Advice advice, double estimatedReduction, double shareOfBest,
            double medianWithoutMs, double medianWithMs, double measuredReduction, double sizeMb, boolean slower,
            boolean clearlySlower) {

        static final List<String> HEADER = List.of("statement", "tool", "answered", "indexes", "index_count",
                "estimated_reduction", "share_of_best", "median_without_ms", "median_with_ms", "measured_reduction",
                "size_mb", "slower", "clearly_slower", "error");

        List<?> line() {
            return List.of(statement, tool, advice.answered(),
                    advice.indexes().stream().map(AdvisedIndex::toString).collect(Collectors.joining("; ")),
                    advice.indexes().size(), estimatedReduction, shareOfBest, medianWithoutMs, medianWithMs,
                    measuredReduction, sizeMb, slower, clearlySlower, advice.error());
        }
    }

    /** One tool over all statements of a set. */
    record Summary(String tool, int statements, int answered, int withAdvice, double meanEstimated, double meanShare,
            int nearlyBest, double meanMeasured, double medianMeasured, int indexes, double sizeMb, int slower,
            int clearlySlower) {

        static final List<String> HEADER = List.of("tool", "statements", "answered", "with_advice",
                "mean_estimated_reduction", "mean_share_of_best", "share_at_least_95", "mean_measured_reduction",
                "median_measured_reduction", "indexes", "size_mb", "slower", "clearly_slower");

        List<?> line() {
            return List.of(tool, statements, answered, withAdvice, meanEstimated, meanShare, nearlyBest, meanMeasured,
                    medianMeasured, indexes, sizeMb, slower, clearlySlower);
        }
    }

    /** How often the advice of QueryDoctor makes a statement faster than the advice of a rival. */
    record Duel(String rival, int better, int equal, int worse) {

        static final List<String> HEADER = List.of("rival", "querydoctor_better", "equal", "querydoctor_worse");

        List<?> line() {
            return List.of(rival, better, equal, worse);
        }
    }

    private final List<Result> results = new ArrayList<>();
    private final double noise = AnalysisOptions.DEFAULTS.noiseThreshold();

    List<Result> results() {
        return results;
    }

    /** @param runs timed runs per state; 0 leaves out every measurement with a real index */
    void run(List<Path> files, Map<String, Map<String, Advice>> rivals, ConnectionProfile profile, String benchmarkId,
            int runs, PrintStream log) throws IOException, DatabaseException {
        for (Path file : files) {
            String id = FindingsCollector.id(file);
            Map<String, Advice> given = rivals.getOrDefault(id, Map.of());
            if (!given.keySet().containsAll(RIVALS)) {
                throw new IOException("The advice file has no complete answer for " + id + ".");
            }
            String text = Files.readString(file);
            Map<String, Advice> advice = new LinkedHashMap<>();
            advice.put(QUERYDOCTOR, queryDoctor(text, profile));
            RIVALS.forEach(tool -> advice.put(tool, given.get(tool)));
            statement(id, text.strip().replaceFirst(";$", ""), advice, best(file, profile), profile, benchmarkId, runs);
            log.println(id + advice.entrySet().stream().map(e -> "  " + e.getKey() + ": " + (e.getValue().answered()
                    ? e.getValue().indexes() : e.getValue().error())).collect(Collectors.joining()));
        }
    }

    private static Advice queryDoctor(String sql, ConnectionProfile profile) {
        AnalysisReport report = new AnalysisCoordinator().analyze(new AnalysisRequest("compare", sql, List.of(),
                profile.id(), 0, Optional.empty(), AnalysisOptions.DEFAULTS), profile, new AnalysisControl(stage -> { }));
        Set<AdvisedIndex> first = new LinkedHashSet<>();
        report.recommendations().stream().limit(1).map(r -> r.candidate()).forEach(c -> first.add(index(c)));
        return new Advice(first, report.status() == AnalysisStatus.COMPLETED ? ""
                : report.problem().map(p -> p.message()).orElse(report.status().name()));
    }

    private static AdvisedIndex index(IndexCandidate candidate) {
        String keys = candidate.keyList();
        return new AdvisedIndex(candidate.relationName(), keys.substring(1, keys.length() - 1));
    }

    /** The best single index of the full search of RQ2, NaN without a gain above ε or for refused statements. */
    private double best(Path file, ConnectionProfile profile) throws IOException {
        Rq2Runner search = new Rq2Runner();
        search.run(List.of(file), profile);
        return search.results().stream().filter(r -> r.method() == Rq2Runner.Method.FULL)
                .mapToDouble(Rq2Runner.Result::bestReduction).filter(r -> r > noise).findFirst().orElse(Double.NaN);
    }

    private void statement(String id, String sql, Map<String, Advice> advice, double best, ConnectionProfile profile,
            String benchmarkId, int runs) throws DatabaseException {
        Map<String, Double> estimated = new LinkedHashMap<>();
        IndexSetTester tester = new IndexSetTester();
        try (DatabaseSession session = new SessionManager().open(profile, TIME)) {
            for (Map.Entry<String, Advice> tool : advice.entrySet()) {
                Set<AdvisedIndex> indexes = tool.getValue().indexes();
                estimated.put(tool.getKey(), indexes.isEmpty() ? 0 : tester.estimate(session, sql, indexes).reduction());
            }
        }
        Optional<Measured> measured = Optional.empty();
        if (runs > 0) {
            Set<Set<AdvisedIndex>> sets = new LinkedHashSet<>();
            sets.add(Set.of());
            advice.values().forEach(a -> sets.add(a.indexes()));
            try (DatabaseSession session = new SessionManager().openForBenchmark(profile, TIME)) {
                BenchmarkTarget.verify(session, benchmarkId);
                measured = Optional.of(tester.time(session, sql, List.copyOf(sets), runs,
                        BenchmarkRequest.DEFAULT_WARMUPS));
            }
        }
        for (Map.Entry<String, Advice> tool : advice.entrySet()) {
            results.add(result(id, tool.getKey(), tool.getValue(), estimated.get(tool.getKey()), best, measured));
        }
    }

    private Result result(String id, String tool, Advice advice, double estimated, double best,
            Optional<Measured> measured) {
        double share = estimated / best;
        if (measured.isEmpty()) {
            return new Result(id, tool, advice, estimated, share, Double.NaN, Double.NaN, Double.NaN, Double.NaN, false,
                    false);
        }
        Timing without = measured.get().times().get(Set.of());
        Timing with = measured.get().times().get(advice.indexes());
        double reduction = (without.medianMillis() - with.medianMillis()) / without.medianMillis();
        double size = advice.indexes().stream().mapToLong(measured.get().sizes()::get).sum() / 1048576.0;
        boolean slower = reduction < -noise;
        return new Result(id, tool, advice, estimated, share, without.medianMillis(), with.medianMillis(), reduction,
                size, slower, slower && with.lowerQuartileMillis() > without.upperQuartileMillis());
    }

    static List<Summary> summarize(List<Result> results) {
        Map<String, List<Result>> tools = results.stream()
                .collect(Collectors.groupingBy(Result::tool, LinkedHashMap::new, Collectors.toList()));
        List<Summary> summary = new ArrayList<>();
        tools.forEach((tool, all) -> {
            double[] shares = known(all.stream().mapToDouble(Result::shareOfBest).toArray());
            double[] measured = known(all.stream().mapToDouble(Result::measuredReduction).toArray());
            summary.add(new Summary(tool, all.size(), count(all, r -> r.advice().answered()),
                    count(all, r -> !r.advice().indexes().isEmpty()),
                    mean(all.stream().mapToDouble(Result::estimatedReduction).toArray()), mean(shares),
                    (int) Arrays.stream(shares).filter(s -> s >= 0.95).count(), mean(measured),
                    measured.length == 0 ? Double.NaN : Timing.of(Arrays.stream(measured).boxed().toList()).medianMillis(),
                    all.stream().mapToInt(r -> r.advice().indexes().size()).sum(),
                    all.stream().mapToDouble(Result::sizeMb).sum(), count(all, Result::slower),
                    count(all, Result::clearlySlower)));
        });
        return summary;
    }

    static List<Duel> duels(List<Result> results) {
        Map<String, Result> own = results.stream().filter(r -> r.tool().equals(QUERYDOCTOR))
                .collect(Collectors.toMap(Result::statement, r -> r));
        List<Duel> duels = new ArrayList<>();
        for (String rival : RIVALS) {
            int[] counts = new int[3];
            results.stream().filter(r -> r.tool().equals(rival) && !Double.isNaN(r.medianWithMs()))
                    .forEach(r -> counts[1 + compare(own.get(r.statement()), r)]++);
            duels.add(new Duel(rival, counts[0], counts[1], counts[2]));
        }
        return duels;
    }

    /** Below 0 when the first is faster, 0 when both are equal by the rules. */
    private static int compare(Result a, Result b) {
        double difference = Math.abs(a.medianWithMs() - b.medianWithMs());
        boolean equal = a.advice().indexes().equals(b.advice().indexes()) || difference <= EQUAL_MILLIS
                || difference <= EQUAL_SHARE * Math.max(a.medianWithMs(), b.medianWithMs());
        return equal ? 0 : a.medianWithMs() < b.medianWithMs() ? -1 : 1;
    }

    private static int count(List<Result> results, java.util.function.Predicate<Result> test) {
        return (int) results.stream().filter(test).count();
    }

    private static double[] known(double[] values) {
        return Arrays.stream(values).filter(v -> !Double.isNaN(v)).toArray();
    }

    private static double mean(double[] values) {
        return Arrays.stream(values).average().orElse(Double.NaN);
    }

    static String shown(Summary s) {
        return String.format(Locale.ROOT, "%-14s %3d %8d %11d %9s %6s %11d %9s %7s %8d %8s %6d %7d", s.tool(),
                s.statements(), s.answered(), s.withAdvice(), Csv.shown(s.meanEstimated()), Csv.shown(s.meanShare()),
                s.nearlyBest(), Csv.shown(s.meanMeasured()), Csv.shown(s.medianMeasured()), s.indexes(),
                Csv.shown(s.sizeMb()), s.slower(), s.clearlySlower());
    }
}
