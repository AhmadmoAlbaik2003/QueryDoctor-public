package com.querydoctor.eval;

import com.querydoctor.candidate.BeamSearchGenerator;
import com.querydoctor.candidate.CandidatePruner;
import com.querydoctor.candidate.ExhaustiveGenerator;
import com.querydoctor.db.CatalogReader;
import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.db.DatabaseException;
import com.querydoctor.db.DatabaseSession;
import com.querydoctor.db.HypotheticalIndexEvaluator;
import com.querydoctor.db.HypotheticalIndexEvaluator.Trials;
import com.querydoctor.db.PlanReader;
import com.querydoctor.db.SessionManager;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.CandidateSet;
import com.querydoctor.model.index.DroppedCandidate;
import com.querydoctor.model.index.DroppedCandidate.Reason;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.parse.CheckedStatement;
import com.querydoctor.parse.SqlFeatureExtractor;
import com.querydoctor.parse.StaticAnalyzer;
import com.querydoctor.parse.UnsupportedSqlException;
import com.querydoctor.plan.PlanDiagnosisEngine;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * RQ2 (Table 3.13): how much of the best cost reduction the limited search keeps, and at what
 * cost in planner calls and time. All methods of one statement share one session, so they see the
 * same statistics and planner settings.
 */
final class Rq2Runner {

    static final List<Integer> BEAM_WIDTHS = List.of(2, 4, 8);
    static final List<Integer> BUDGETS = List.of(3, 5, 10);

    /** The full search only covers statements with at most this many usable columns per table. */
    static final int MAX_USABLE_COLUMNS = 8;
    /** L of the beam search, as in normal analysis. */
    static final int MAX_WIDTH = 3;

    /**
     * Width of the full search. Larger than L, because the required pattern of the beam search (all
     * equality columns, then the order or a range column) is not limited by L and reaches 4 on these
     * tables. A reference must cover every key the method can propose.
     */
    static final int FULL_WIDTH = 4;

    private static final Duration TIME = Duration.ofMinutes(10);

    enum Method { FULL, SINGLE, BEAM }

    /**
     * One method on one statement. Beam width and budget are 0 for the references.
     *
     * @param bestReduction best relative cost reduction among the tested candidates, NaN without a trial
     * @param shareOfFull   bestReduction over that of the full search; NaN when the full search found
     *                      no gain above ε
     */
    record Result(String statement, Method method, int beamWidth, int budget, int usableColumns, int pool,
            int tested, int plannerCalls, int searchLimitDropped, int budgetDropped, double bestReduction,
            String bestIndex, double shareOfFull, double generateMillis, double testMillis) {

        static final List<String> HEADER = List.of("statement", "method", "beam_width", "budget",
                "usable_columns", "pool", "tested", "planner_calls", "search_limit_dropped", "budget_dropped",
                "best_reduction", "best_index", "share_of_full", "generate_ms", "test_ms");

        List<?> line() {
            return List.of(statement, method, beamWidth, budget, usableColumns, pool, tested, plannerCalls,
                    searchLimitDropped, budgetDropped, bestReduction, bestIndex, shareOfFull, generateMillis,
                    testMillis);
        }
    }

    /** A statement that could not be measured, with the reason. */
    record Skipped(String statement, String reason) {
    }

    private final List<Result> results = new ArrayList<>();
    private final List<Skipped> skipped = new ArrayList<>();
    private final AnalysisOptions defaults = AnalysisOptions.DEFAULTS;

    /** One line of the summary: a method, and for the beam search one setting, over all statements. */
    record Summary(Method method, int beamWidth, int budget, int statements, int withGain, double meanShare,
            double minShare, int nearlyAll, double meanPlannerCalls, double meanTestMillis) {

        static final List<String> HEADER = List.of("method", "beam_width", "budget", "statements",
                "with_gain", "mean_share", "min_share", "share_at_least_95", "mean_planner_calls", "mean_test_ms");

        List<?> line() {
            return List.of(method, beamWidth, budget, statements, withGain, meanShare, minShare, nearlyAll,
                    meanPlannerCalls, meanTestMillis);
        }
    }

    /** Shares count only statements where the full search found a gain above ε. */
    static List<Summary> summarize(List<Result> results) {
        Map<String, List<Result>> groups = new LinkedHashMap<>();
        results.forEach(r -> groups.computeIfAbsent(r.method() + " " + r.beamWidth() + " " + r.budget(),
                k -> new ArrayList<>()).add(r));
        List<Summary> summary = new ArrayList<>();
        for (List<Result> group : groups.values()) {
            Result first = group.get(0);
            double[] shares = group.stream().mapToDouble(Result::shareOfFull).filter(s -> !Double.isNaN(s)).toArray();
            summary.add(new Summary(first.method(), first.beamWidth(), first.budget(), group.size(), shares.length,
                    Arrays.stream(shares).average().orElse(Double.NaN),
                    Arrays.stream(shares).min().orElse(Double.NaN),
                    (int) Arrays.stream(shares).filter(s -> s >= 0.95).count(),
                    group.stream().mapToInt(Result::plannerCalls).average().orElse(Double.NaN),
                    group.stream().mapToDouble(Result::testMillis).average().orElse(Double.NaN)));
        }
        return summary;
    }

    List<Result> results() {
        return results;
    }

    List<Skipped> skipped() {
        return skipped;
    }

    void run(List<Path> files, ConnectionProfile profile) throws IOException {
        for (Path file : files) {
            String id = FindingsCollector.id(file);
            try {
                statement(id, Files.readString(file), profile);
            } catch (UnsupportedSqlException | DatabaseException e) {
                skipped.add(new Skipped(id, e.getMessage()));
            }
        }
    }

    private void statement(String id, String text, ConnectionProfile profile)
            throws UnsupportedSqlException, DatabaseException {
        CheckedStatement checked = new SqlFeatureExtractor().extract(text, List.of());
        QueryFeatures features = checked.features();
        String sql = checked.plannableSql();
        try (DatabaseSession session = new SessionManager().open(profile, TIME)) {
            if (session.hypoPg().isEmpty()) {
                throw new DatabaseException(DatabaseException.Kind.OTHER, "HypoPG is not installed.");
            }
            SchemaMetadata metadata = new CatalogReader().read(session, features);
            ExecutionPlan plan = new PlanReader().read(session, sql);
            List<PlanFinding> findings = new ArrayList<>(new StaticAnalyzer().check(features));
            findings.addAll(new PlanDiagnosisEngine().diagnose(plan, features, metadata, defaults));
            int columns = ExhaustiveGenerator.usableColumns(features, metadata);
            if (columns > MAX_USABLE_COLUMNS) {
                skipped.add(new Skipped(id, columns + " usable columns, more than " + MAX_USABLE_COLUMNS + "."));
                return;
            }
            Result full = measure(id, Method.FULL, 0, 0, columns, Double.NaN, session, sql, () -> new CandidateSet(
                    new ExhaustiveGenerator(FULL_WIDTH).generate(features, findings, metadata).kept(), List.of()));
            results.add(full);
            double reference = full.bestReduction() > defaults.noiseThreshold() ? full.bestReduction() : Double.NaN;
            results.add(measure(id, Method.SINGLE, 0, 0, columns, reference, session, sql,
                    () -> new ExhaustiveGenerator(1).generate(features, findings, metadata)));
            for (int beamWidth : BEAM_WIDTHS) {
                for (int budget : BUDGETS) {
                    AnalysisOptions options = new AnalysisOptions(beamWidth, MAX_WIDTH, budget,
                            defaults.noiseThreshold(), defaults.minRows(), defaults.sortLimitFactor(), TIME);
                    results.add(measure(id, Method.BEAM, beamWidth, budget, columns, reference, session, sql, () -> {
                        CandidateSet pool = new BeamSearchGenerator(options).generate(features, findings, metadata);
                        CandidateSet shortlist = new CandidatePruner(options).shortlist(pool, features, metadata);
                        List<DroppedCandidate> dropped = new ArrayList<>(pool.dropped());
                        dropped.addAll(shortlist.dropped());
                        return new CandidateSet(shortlist.kept(), dropped);
                    }));
                }
            }
        }
    }

    /** @param candidates the candidates to test, and those dropped on the way */
    private Result measure(String id, Method method, int beamWidth, int budget, int columns, double reference,
            DatabaseSession session, String sql, Supplier<CandidateSet> candidates) throws DatabaseException {
        long start = System.nanoTime();
        CandidateSet set = candidates.get();
        double generate = (System.nanoTime() - start) / 1e6;
        start = System.nanoTime();
        Trials trials = new HypotheticalIndexEvaluator()
                .evaluate(session, sql, set.kept(), defaults.noiseThreshold());
        double test = (System.nanoTime() - start) / 1e6;

        double best = Double.NaN;
        String bestIndex = "";
        for (CandidateEvaluation evaluation : trials.evaluations()) {
            if (evaluation.reduction().isPresent()
                    && (Double.isNaN(best) || evaluation.reduction().getAsDouble() > best)) {
                best = evaluation.reduction().getAsDouble();
                IndexCandidate c = evaluation.candidate();
                bestIndex = c.relationName() + " " + c.keyList();
            }
        }
        long searchLimit = set.dropped().stream().filter(d -> d.reason() == Reason.SEARCH_LIMIT).count();
        long overBudget = set.dropped().stream().filter(d -> d.reason() == Reason.BUDGET).count();
        int pool = set.kept().size() + (int) overBudget;
        // Finding nothing where the full search found a gain keeps none of it.
        double share = Double.isNaN(reference) ? Double.NaN : Double.isNaN(best) ? 0 : best / reference;
        return new Result(id, method, beamWidth, budget, columns, pool, set.kept().size(), trials.plannerCalls(),
                (int) searchLimit, (int) overBudget, best, bestIndex, share, generate, test);
    }
}
