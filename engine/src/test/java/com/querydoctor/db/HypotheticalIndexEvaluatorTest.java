package com.querydoctor.db;

import static com.querydoctor.db.FakeDatabase.plan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.DatabaseException.Kind;
import com.querydoctor.db.HypotheticalIndexEvaluator.Trials;
import com.querydoctor.model.SampleReports;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.index.IndexCandidate;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Trials that go wrong. {@code EvaluatorIT} shows the normal ones on a real server. */
class HypotheticalIndexEvaluatorTest {

    private static final IndexCandidate ONE = SampleReports.BEST;
    private static final IndexCandidate TWO = SampleReports.UNTESTED;

    private final FakeDatabase server = new FakeDatabase();
    private int plans;

    /** The baseline costs 1,000, and every hypothetical index brings it to 100. */
    @BeforeEach
    void aServerWhereEveryIndexHelps() {
        server.rows("FROM pg_catalog.pg_class", new Object[] {"public.orders"});
        server.rows("hypopg_relation_size", new Object[] {8192L});
        boolean[] exists = {false};
        server.on("hypopg_create_index", () -> {
            exists[0] = true;
            return List.<Object[]>of(new Object[] {55L, "<55>btree_orders"});
        });
        server.on("hypopg_reset", () -> {
            exists[0] = false;
            return List.<Object[]>of(new Object[] {""});
        });
        server.on("EXPLAIN", () -> {
            plans++;
            return List.<Object[]>of(exists[0] ? plan(100, "<55>btree_orders") : plan(1000, null));
        });
    }

    private Trials evaluate(IndexCandidate... candidates) throws DatabaseException {
        return new HypotheticalIndexEvaluator().evaluate(server.ready(), "SELECT 1", List.of(candidates), 0.02);
    }

    private static List<EvaluationStatus> statuses(Trials trials) {
        return trials.evaluations().stream().map(CandidateEvaluation::status).toList();
    }

    @Test
    void everyTrialStartsWithoutTheOneBefore() throws Exception {
        Trials trials = evaluate(ONE, TWO);
        assertEquals(List.of(EvaluationStatus.EVALUATED, EvaluationStatus.EVALUATED), statuses(trials));
        assertEquals(0.9, trials.evaluations().get(1).reduction().orElseThrow(), 1e-9);
        assertEquals(List.of(), trials.limitations());
        assertEquals(plans, trials.plannerCalls());
        assertEquals(4, plans, "a baseline before, two trials and a baseline after");
        // Before the baseline, before each trial and before the last baseline.
        assertEquals(4, FakeDatabase.count(server.log(), line -> line.contains("hypopg_reset")));
    }

    @Test
    void nothingToTestAsksNothing() throws Exception {
        assertEquals(0, evaluate().plannerCalls());
        assertEquals(List.of(), server.log());
    }

    @Test
    void withoutHypoPgOrTheRightToUseItNothingIsTested() throws Exception {
        server.fail("hypopg_reset", "42501");
        Trials forbidden = evaluate(ONE);
        assertEquals(List.of(EvaluationStatus.UNAVAILABLE), statuses(forbidden));
        assertTrue(forbidden.limitations().get(0).contains("cannot use HypoPG"));

        server.rows("pg_extension");
        Trials missing = evaluate(ONE, TWO);
        assertEquals(List.of(EvaluationStatus.UNAVAILABLE, EvaluationStatus.UNAVAILABLE), statuses(missing));
        assertTrue(missing.limitations().get(0).contains("not installed"));
        assertEquals(0, plans);
    }

    /** Table 3.12, session contamination: a pooler may hand the work to another server process. */
    @Test
    void aTrialOnAnotherServerProcessDoesNotCount() throws Exception {
        DatabaseSession session = server.ready();
        server.rows("pg_backend_pid", new Object[] {101});
        Trials trials = new HypotheticalIndexEvaluator().evaluate(session, "SELECT 1", List.of(ONE), 0.02);
        assertEquals(List.of(EvaluationStatus.FAILED), statuses(trials));
        assertTrue(trials.evaluations().get(0).reduction().isEmpty(), "its cost must not be shown");
    }

    @Test
    void aTableDroppedMeanwhileFailsOnlyItsTrial() throws Exception {
        int[] lookups = {0};
        server.on("FROM pg_catalog.pg_class", () ->
                lookups[0]++ == 0 ? List.of() : List.<Object[]>of(new Object[] {"public.orders"}));
        assertEquals(List.of(EvaluationStatus.FAILED, EvaluationStatus.EVALUATED), statuses(evaluate(ONE, TWO)));
        assertTrue(server.ran("ROLLBACK TO"));
    }

    @Test
    void aPlanThatCannotBeReadFailsOnlyItsTrial() throws Exception {
        int[] calls = {0};
        server.on("EXPLAIN", () -> List.<Object[]>of(calls[0]++ == 1 ? new Object[] {"{}"} : plan(1000, null)));
        assertEquals(List.of(EvaluationStatus.FAILED, EvaluationStatus.EVALUATED), statuses(evaluate(ONE, TWO)));
    }

    @ParameterizedTest
    @CsvSource({"57014, TIMEOUT", "08006, CONNECTION"})
    void someFailuresEndTheWholeAnalysis(String state, Kind kind) {
        server.fail("hypopg_create_index", state);
        assertEquals(kind, assertThrows(DatabaseException.class, () -> evaluate(ONE, TWO)).kind());
        assertEquals(1, FakeDatabase.count(server.log(), line -> line.contains("hypopg_create_index")));
        server.fail("hypopg_reset", state);
        assertEquals(kind, assertThrows(DatabaseException.class, () -> evaluate(ONE)).kind());
    }

    @ParameterizedTest
    @CsvSource({"1020, false", "980, false", "1021, true", "979, true"})
    void aBaselineThatMovesMoreThanTheNoiseIsReported(double after, boolean reported) throws Exception {
        int[] calls = {0};
        server.on("EXPLAIN", () -> List.<Object[]>of(plan(calls[0]++ < 2 ? 1000 : after, null)));
        assertEquals(reported, !evaluate(ONE).limitations().isEmpty());
    }

    @Test
    void theTextOfTheDriverNeverReachesTheUser() {
        server.on("EXPLAIN", () -> {
            throw new SQLException("driver-text", "42P01");
        });
        DatabaseException e = assertThrows(DatabaseException.class, () -> evaluate(ONE));
        assertFalse(e.getMessage().contains("driver-text"));
    }
}
