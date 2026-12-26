package com.querydoctor.coordinator;

import com.querydoctor.candidate.BeamSearchGenerator;
import com.querydoctor.candidate.CandidatePruner;
import com.querydoctor.db.CatalogReader;
import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.db.DatabaseException;
import com.querydoctor.db.DatabaseSession;
import com.querydoctor.db.HypotheticalIndexEvaluator;
import com.querydoctor.db.HypotheticalIndexEvaluator.Trials;
import com.querydoctor.db.PlanReader;
import com.querydoctor.db.SessionManager;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisProblem;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStage;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.analysis.RunMetrics;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.CandidateSet;
import com.querydoctor.model.index.DroppedCandidate;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.schema.DatabaseInfo;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.parse.CheckedStatement;
import com.querydoctor.parse.SqlFeatureExtractor;
import com.querydoctor.parse.StaticAnalyzer;
import com.querydoctor.parse.UnsupportedSqlException;
import com.querydoctor.plan.PlanDiagnosisEngine;
import com.querydoctor.rank.CandidateRanker;
import com.querydoctor.rank.CandidateRanker.Ranking;
import com.querydoctor.rank.Evidence;
import com.querydoctor.rank.RecommendationExplainer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * One analysis (Listing 3.3): the stages run in order, each adds what it found, and the end is always one
 * report.
 */
final class AnalysisRun {

    private final AnalysisRequest request;
    private final AnalysisOptions options;
    private final ConnectionProfile profile;
    private final AnalysisControl control;
    private final AnalysisClock clock;

    private Optional<DatabaseInfo> database = Optional.empty();
    private Optional<SchemaMetadata> metadata = Optional.empty();
    private Optional<ExecutionPlan> baseline = Optional.empty();
    private final List<PlanFinding> findings = new ArrayList<>();
    private List<CandidateEvaluation> ranked = List.of();
    private final List<DroppedCandidate> dropped = new ArrayList<>();
    private final List<String> limitations = new ArrayList<>();
    private boolean complete = true;

    private int plannerCalls;

    AnalysisRun(AnalysisRequest request, ConnectionProfile profile, AnalysisControl control) {
        this.request = request;
        this.options = request.options();
        this.profile = profile;
        this.control = control;
        this.clock = new AnalysisClock(options.deadline(), control);
    }

    AnalysisReport report() {
        try {
            AnalysisReport report = execute();
            clock.throwIfOver();
            return report;
        } catch (UnsupportedSqlException e) {
            return build(AnalysisStatus.UNSUPPORTED, new AnalysisProblem(e.getMessage(), e.source()), evidence());
        } catch (DatabaseException e) {
            AnalysisProblem problem = AnalysisProblem.of(e.getMessage());
            return switch (e.kind()) {
                // A request that was cancelled or timed out reports no half-finished results.
                case CANCELLED -> build(AnalysisStatus.CANCELLED, problem, Evidence.none(database));
                case TIMEOUT -> build(AnalysisStatus.FAILED, problem, Evidence.none(database));
                // The static rules ran, so there is valid evidence (Figure 3.9).
                default -> build(AnalysisStatus.PARTIAL, problem, evidence());
            };
        } catch (RuntimeException e) {
            return build(AnalysisStatus.FAILED, AnalysisProblem.unexpected(e), Evidence.none(database));
        }
    }

    private AnalysisReport execute() throws UnsupportedSqlException, DatabaseException {
        clock.enter(AnalysisStage.VALIDATE);
        CheckedStatement statement = new SqlFeatureExtractor().extract(request.sql(), request.parameters());

        clock.enter(AnalysisStage.CHECK_SQL_RULES);
        findings.addAll(new StaticAnalyzer().check(statement.features()));

        clock.enter(AnalysisStage.CONNECT);
        try (DatabaseSession session = new SessionManager().open(profile, clock.timeLeft())) {
            control.attach(session);
            return analyze(session, statement.features(), statement.plannableSql());
        } finally {
            control.attach(null);
        }
    }

    private AnalysisReport analyze(DatabaseSession session, QueryFeatures features, String sql)
            throws UnsupportedSqlException, DatabaseException {
        database = Optional.of(AnalysisCoordinator.info(session));
        database.get().versionWarning().ifPresent(limitations::add);

        clock.enter(AnalysisStage.READ_CATALOG);
        SchemaMetadata schema = new CatalogReader().read(session, features);
        metadata = Optional.of(schema);

        clock.enter(AnalysisStage.READ_PLAN);
        ExecutionPlan plan = plan(session, features, sql);
        baseline = Optional.of(plan);

        clock.enter(AnalysisStage.DIAGNOSE);
        findings.addAll(new PlanDiagnosisEngine().diagnose(plan, features, schema, options));

        clock.enter(AnalysisStage.GENERATE_CANDIDATES);
        CandidateSet pool = new BeamSearchGenerator(options).generate(features, findings, schema);

        clock.enter(AnalysisStage.PRUNE_CANDIDATES);
        CandidateSet shortlist = new CandidatePruner(options).shortlist(pool, features, schema);
        dropped.addAll(shortlist.dropped());

        clock.enter(AnalysisStage.TEST_CANDIDATES);
        Trials trials = new HypotheticalIndexEvaluator()
                .evaluate(session, sql, shortlist.kept(), options.noiseThreshold());
        plannerCalls += trials.plannerCalls();
        limitations.addAll(trials.limitations());
        if (!trials.limitations().isEmpty()
                || trials.evaluations().stream().anyMatch(e -> e.status() != EvaluationStatus.EVALUATED)) {
            complete = false;
        }

        clock.enter(AnalysisStage.RANK);
        Ranking ranking = new CandidateRanker(options.noiseThreshold()).rank(trials.evaluations());
        ranked = ranking.ranked();
        dropped.addAll(ranking.dropped());

        clock.enter(AnalysisStage.REPORT);
        return build(complete ? AnalysisStatus.COMPLETED : AnalysisStatus.PARTIAL, null, evidence());
    }

    /** The plan that the user saved, if there is a usable one, else a new estimated plan. */
    private ExecutionPlan plan(DatabaseSession session, QueryFeatures features, String sql)
            throws DatabaseException {
        if (request.savedPlan().isPresent()) {
            SavedPlan saved = SavedPlan.read(request.savedPlan().get(), features);
            limitations.add(saved.limitation());
            if (saved.plan().isPresent()) {
                return saved.plan().get();
            }
            complete = false;
        }
        plannerCalls++;
        return new PlanReader().read(session, sql);
    }

    private Evidence evidence() {
        return new Evidence(database, metadata, baseline, findings, ranked, dropped, limitations);
    }

    private AnalysisReport build(AnalysisStatus status, AnalysisProblem problem, Evidence evidence) {
        return new RecommendationExplainer().build(request, status, Optional.ofNullable(problem), evidence, () -> {
            return new RunMetrics(clock.stop(), plannerCalls);
        });
    }
}
