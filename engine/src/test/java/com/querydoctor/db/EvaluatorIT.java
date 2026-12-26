package com.querydoctor.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.HypotheticalIndexEvaluator.Trials;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.schema.IndexKey;
import java.sql.SQLException;
import java.util.AbstractList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The trials of Figure 3.15, with the failures of Table 3.9. */
class EvaluatorIT {

    private static final String SQL = "SELECT b FROM trial WHERE a = 5";

    @BeforeAll
    static void addTable() throws Exception {
        TestDatabase.admin("qd_small", "CREATE TABLE trial (a int, b int)",
                "INSERT INTO trial SELECT i, i FROM generate_series(1, 50000) i", "ANALYZE trial",
                "GRANT SELECT ON trial TO qd_reader");
    }

    private static IndexCandidate candidate(DatabaseSession session, String column) throws DatabaseException {
        long oid = session.query("SELECT 'trial'::regclass::oid::bigint", row -> row.getLong(1)).get(0);
        return new IndexCandidate(oid, "trial", "btree", List.of(IndexKey.column(column, false)),
                List.of(), Optional.empty(), column, "");
    }

    private static long count(DatabaseSession session, String from) throws DatabaseException {
        return session.query("SELECT count(*) FROM " + from, row -> row.getLong(1)).get(0);
    }

    @Test
    void everyTrialStandsAloneAndBuildsNothing() throws Exception {
        try (DatabaseSession session = TestDatabase.open("qd_small")) {
            long indexes = count(session, "pg_index");
            IndexCandidate good = candidate(session, "a");
            IndexCandidate useless = candidate(session, "b");
            IndexCandidate broken = candidate(session, "missing");
            session.query("SELECT hypopg_create_index('CREATE INDEX ON trial (a, b)')", row -> null); // a leftover

            List<CandidateEvaluation> results = new HypotheticalIndexEvaluator()
                    .evaluate(session, SQL, List.of(good, useless, broken, good), 0.02).evaluations();

            assertEquals(List.of(EvaluationStatus.EVALUATED, EvaluationStatus.EVALUATED, EvaluationStatus.FAILED,
                    EvaluationStatus.EVALUATED), results.stream().map(CandidateEvaluation::status).toList());
            assertTrue(results.get(0).reduction().orElseThrow() > 0.9);
            assertEquals(0, results.get(1).reduction().orElseThrow());
            assertEquals(results.get(0), results.get(3)); // Nothing from the failure in between remains.
            assertEquals(0, count(session, "hypopg()"));
            assertEquals(indexes, count(session, "pg_index"));
        }
    }

    /** Table 3.12, session contamination: fail right after creating an index. */
    @Test
    void aFailureRightAfterCreatingAnIndexLeavesNothingForTheNextRequest() throws Exception {
        int backend;
        try (DatabaseSession session = TestDatabase.open("qd_small")) {
            backend = session.backendPid();
            DatabaseException failure = assertThrows(DatabaseException.class,
                    () -> session.attempt(() -> {
                        session.query("SELECT hypopg_create_index('CREATE INDEX ON trial (a)')", row -> null);
                        return session.query("SELECT 1 / 0", row -> null);
                    }));
            assertEquals(DatabaseException.Kind.OTHER, failure.kind());
            assertEquals(1, count(session, "hypopg()"), "a rollback does not remove a hypothetical index");
        }
        try (DatabaseSession next = TestDatabase.open("qd_small")) {
            assertTrue(next.backendPid() != backend, "each request gets its own server process");
            assertEquals(0, count(next, "hypopg()"));
        }
    }

    @Test
    void aBaselineThatChangesDuringTheRunIsReported() throws Exception {
        try (DatabaseSession session = TestDatabase.open("qd_small")) {
            IndexCandidate candidate = candidate(session, "a");
            List<IndexCandidate> changesTheTableOnFirstUse = new AbstractList<>() {
                @Override
                public IndexCandidate get(int index) {
                    try {
                        TestDatabase.admin("qd_small",
                                "INSERT INTO trial SELECT i, i FROM generate_series(1, 50000) i");
                    } catch (SQLException e) {
                        throw new IllegalStateException(e);
                    }
                    return candidate;
                }

                @Override
                public int size() {
                    return 1;
                }
            };
            Trials trials = new HypotheticalIndexEvaluator()
                    .evaluate(session, SQL, changesTheTableOnFirstUse, 0.02);
            assertEquals(1, trials.limitations().size());
            assertTrue(trials.limitations().get(0).contains("changed during the analysis"));
        }
    }
}
