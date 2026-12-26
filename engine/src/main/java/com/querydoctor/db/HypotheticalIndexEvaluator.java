package com.querydoctor.db;

import com.querydoctor.db.DatabaseException.Kind;
import com.querydoctor.db.DatabaseSession.HypoPg;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.plan.ExecutionPlan;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Asks the planner what it would do if a candidate existed (Listing 2.6, Figure 3.15). HypoPG
 * only describes the index to this session; nothing is built.
 */
public final class HypotheticalIndexEvaluator {

    /**
     * @param evaluations  one per candidate, in the order of the shortlist
     * @param plannerCalls plans requested by the evaluator
     * @param limitations  what went wrong, in words for the user
     */
    public record Trials(List<CandidateEvaluation> evaluations, int plannerCalls, List<String> limitations) {

        public Trials {
            evaluations = List.copyOf(evaluations);
            limitations = List.copyOf(limitations);
        }
    }

    private record HypotheticalIndex(long oid, String name) {
    }

    private final PlanReader planReader = new PlanReader();

    /**
     * Tests each candidate alone.
     *
     * @param noiseThreshold change of the baseline cost that is accepted during the run
     */
    public Trials evaluate(DatabaseSession session, String plannableSql, List<IndexCandidate> shortlist,
            double noiseThreshold) throws DatabaseException {
        if (shortlist.isEmpty()) {
            return new Trials(List.of(), 0, List.of());
        }
        if (session.hypoPg().isEmpty()) {
            return untested(shortlist, "HypoPG is not installed in this database, so no index was tested.");
        }
        HypoPg hypoPg = session.hypoPg().get();
        try {
            session.attempt(() -> {
                reset(session, hypoPg);
                // Otherwise a server setting could make the planner ignore every candidate.
                return session.query("SELECT pg_catalog.set_config('hypopg.enabled', 'on', false)", row -> null);
            });
        } catch (DatabaseException e) {
            throwIfFatal(e);
            return untested(shortlist, "The database user cannot use HypoPG, so no index was tested.");
        }

        double baseline = planReader.read(session, plannableSql).root().totalCost();
        List<CandidateEvaluation> evaluations = new ArrayList<>();
        for (IndexCandidate candidate : shortlist) {
            evaluations.add(trial(session, hypoPg, plannableSql, candidate, baseline));
        }
        reset(session, hypoPg);
        double repeated = planReader.read(session, plannableSql).root().totalCost();

        List<String> limitations = Math.abs(repeated - baseline) <= noiseThreshold * baseline
                ? List.of()
                : List.of("The tables or their statistics changed during the analysis, so the costs may not "
                        + "be comparable. Run it again.");
        return new Trials(evaluations, shortlist.size() + 2, limitations);
    }

    private CandidateEvaluation trial(DatabaseSession session, HypoPg hypoPg, String plannableSql,
            IndexCandidate candidate, double baseline) throws DatabaseException {
        try {
            return session.attempt(() -> {
                reset(session, hypoPg);
                HypotheticalIndex index = create(session, hypoPg, candidate);
                long size = session.query("SELECT " + hypoPg.schema() + ".hypopg_relation_size(?::oid)",
                        row -> row.getLong(1), index.oid()).get(0);
                ExecutionPlan plan = planReader.read(session, plannableSql);
                if (session.currentBackend() != session.backendPid()) {
                    return CandidateEvaluation.notEvaluated(candidate, EvaluationStatus.FAILED);
                }
                boolean used = plan.nodes().anyMatch(node -> node.indexName().equals(Optional.of(index.name())));
                return new CandidateEvaluation(candidate, EvaluationStatus.EVALUATED,
                        Optional.of(baseline), Optional.of(plan.root().totalCost()), Optional.of(size), used);
            });
        } catch (DatabaseException e) {
            throwIfFatal(e);
            return CandidateEvaluation.notEvaluated(candidate, EvaluationStatus.FAILED);
        }
    }

    private static HypotheticalIndex create(DatabaseSession session, HypoPg hypoPg, IndexCandidate candidate)
            throws DatabaseException {
        // With its schema, the name cannot mean a table of the same name in another schema.
        String table = session.query("""
                SELECT quote_ident(n.nspname) || '.' || quote_ident(c.relname)
                FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                WHERE c.oid = ?::oid""", row -> row.getString(1), candidate.relationOid()).stream().findFirst()
                .orElseThrow(() -> new DatabaseException(Kind.OTHER, "The table was dropped."));
        return session.query("SELECT indexrelid, indexname FROM " + hypoPg.schema() + ".hypopg_create_index(?)",
                row -> new HypotheticalIndex(row.getLong(1), row.getString(2)), candidate.toDdl(table)).get(0);
    }

    private static void reset(DatabaseSession session, HypoPg hypoPg) throws DatabaseException {
        session.query("SELECT " + hypoPg.schema() + ".hypopg_reset()", row -> null);
    }

    private static Trials untested(List<IndexCandidate> shortlist, String reason) {
        return new Trials(shortlist.stream()
                .map(c -> CandidateEvaluation.notEvaluated(c, EvaluationStatus.UNAVAILABLE)).toList(),
                0, List.of(reason));
    }

    /** These end the whole analysis and not only one trial. */
    private static void throwIfFatal(DatabaseException e) throws DatabaseException {
        if (e.kind() == Kind.TIMEOUT || e.kind() == Kind.CANCELLED || e.kind() == Kind.CONNECTION) {
            throw e;
        }
    }
}
