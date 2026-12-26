package com.querydoctor.coordinator;

import com.querydoctor.db.BenchmarkRunner;
import com.querydoctor.db.BenchmarkTarget;
import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.db.DatabaseException;
import com.querydoctor.db.DatabaseException.Kind;
import com.querydoctor.db.DatabaseSession;
import com.querydoctor.db.SessionManager;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisProblem;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.benchmark.BenchmarkMeasurement;
import com.querydoctor.model.benchmark.BenchmarkReport;
import com.querydoctor.model.benchmark.BenchmarkRequest;
import com.querydoctor.model.benchmark.BenchmarkResult;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.parse.SqlFeatureExtractor;
import com.querydoctor.parse.UnsupportedSqlException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntConsumer;

/**
 * The steps of one benchmark request (UC-06): checks the benchmark database, analyzes the statement
 * there, then measures the recommended indexes as real indexes. Reached only through
 * {@link AnalysisCoordinator#benchmark}. Never throws.
 */
final class BenchmarkFlow {

    private static final int CLEANUP_ATTEMPTS = 4;
    private static final Duration CLEANUP_TIME = Duration.ofSeconds(10);

    private final AnalysisCoordinator coordinator;

    BenchmarkFlow(AnalysisCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    BenchmarkReport run(BenchmarkRequest request, ConnectionProfile profile, AnalysisControl control,
            AnalysisCoordinator.RunProgress progress) {
        long start = System.nanoTime();
        List<BenchmarkResult> results = new ArrayList<>();
        List<String> limitations = new ArrayList<>();
        List<String> leftBehind = new ArrayList<>();
        Optional<AnalysisReport> analysis = Optional.empty();
        AnalysisStatus status;
        AnalysisProblem problem = null;
        try (DatabaseSession session = new SessionManager().openForBenchmark(profile, request.deadline())) {
            control.attach(session);
            BenchmarkRunner runner = new BenchmarkRunner();
            BenchmarkTarget.verify(session, request.benchmarkId());
            runner.removeLeftovers(session);

            control.attach(null); // The analysis attaches its own session.
            AnalysisReport report = coordinator.analyze(
                    within(request.analysis(), request.deadline().minus(elapsed(start))), profile, control);
            analysis = Optional.of(report);
            control.attach(session);
            // Partial without a problem means only that some evidence is missing, such as HypoPG.
            boolean usable = report.status() == AnalysisStatus.COMPLETED
                    || report.status() == AnalysisStatus.PARTIAL && report.problem().isEmpty();
            if (!usable) {
                return new BenchmarkReport(request, report.status() == AnalysisStatus.PARTIAL
                        ? AnalysisStatus.FAILED : report.status(), report.problem(), analysis, results,
                        report.status() == AnalysisStatus.CANCELLED ? List.of() : List.of(
                                "The analysis on the benchmark database did not complete, so nothing was measured."),
                        elapsed(start));
            }

            measure(session, runner, request, report.recommendations(), progress, results, limitations, leftBehind);
            control.throwIfCancelled();
            status = AnalysisStatus.COMPLETED;
        } catch (DatabaseException e) {
            problem = AnalysisProblem.of(e.getMessage());
            status = e.kind() == Kind.CANCELLED ? AnalysisStatus.CANCELLED
                    : results.isEmpty() ? AnalysisStatus.FAILED : AnalysisStatus.PARTIAL;
        } catch (UnsupportedSqlException e) {
            // The analysis checked the statement already, so this cannot happen.
            problem = new AnalysisProblem(e.getMessage(), e.source());
            status = AnalysisStatus.UNSUPPORTED;
        } catch (RuntimeException e) {
            problem = AnalysisProblem.unexpected(e);
            status = AnalysisStatus.FAILED;
        } finally {
            control.attach(null);
        }
        if (!leftBehind.isEmpty() && !removeLater(profile, request.benchmarkId())) {
            limitations.addAll(leftBehind);
        }
        return new BenchmarkReport(request, status, Optional.ofNullable(problem), analysis, results, limitations,
                elapsed(start));
    }

    /** Measures one recommended index after the other. What was measured stays valid when a later one fails. */
    private static void measure(DatabaseSession session, BenchmarkRunner runner, BenchmarkRequest request,
            List<Recommendation> recommendations, AnalysisCoordinator.RunProgress progress,
            List<BenchmarkResult> results, List<String> limitations, List<String> leftBehind)
            throws DatabaseException, UnsupportedSqlException {
        List<Recommendation> chosen = BenchmarkChoice.choose(recommendations, request.keys(), limitations);
        if (chosen.isEmpty()) {
            limitations.add("No recommended index to measure.");
        }
        String sql = new SqlFeatureExtractor()
                .extract(request.analysis().sql(), request.analysis().parameters()).plannableSql();
        int total = 2 * request.runs() * chosen.size();
        double noise = request.analysis().options().noiseThreshold();
        for (int i = 0; i < chosen.size(); i++) {
            Recommendation recommendation = chosen.get(i);
            int before = 2 * request.runs() * i;
            IntConsumer done = runs -> progress.runs(before + runs, total);
            BenchmarkMeasurement measurement = runner.measure(session, sql, recommendation.candidate(),
                    request.runs(), request.warmups(), done, leftBehind);
            results.add(BenchmarkConfidence.result(recommendation, measurement, noise));
        }
    }

    /** The analysis has its own limit, but the benchmark must end in time as well. */
    private static AnalysisRequest within(AnalysisRequest analysis, Duration left) {
        AnalysisOptions options = analysis.options();
        return options.deadline().compareTo(left) <= 0 ? analysis
                : new AnalysisRequest(analysis.requestId(), analysis.sql(), analysis.parameters(), analysis.profileId(),
                        analysis.documentVersion(), analysis.savedPlan(), options.withDeadline(left));
    }

    /**
     * Removes the index in a new session when the first one could not, for example because the
     * connection was lost. The server may need a moment until it notices that the first one is gone.
     */
    private static boolean removeLater(ConnectionProfile profile, String benchmarkId) {
        for (int attempt = 1; attempt <= CLEANUP_ATTEMPTS; attempt++) {
            try (DatabaseSession session = new SessionManager().openForBenchmark(profile, CLEANUP_TIME)) {
                BenchmarkTarget.verify(session, benchmarkId);
                new BenchmarkRunner().removeLeftovers(session);
                return true;
            } catch (DatabaseException e) {
                if (e.kind() != Kind.REFUSED) {
                    return false;
                }
            }
            try {
                Thread.sleep(1_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private static Duration elapsed(long start) {
        return Duration.ofNanos(System.nanoTime() - start);
    }
}
