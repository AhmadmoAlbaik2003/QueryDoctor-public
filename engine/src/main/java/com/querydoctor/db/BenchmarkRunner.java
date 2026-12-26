package com.querydoctor.db;

import com.querydoctor.db.DatabaseException.Kind;
import com.querydoctor.model.benchmark.BenchmarkMeasurement;
import com.querydoctor.model.benchmark.BenchmarkMeasurement.Timing;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.plan.ExecutionPlan;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntConsumer;

/**
 * Builds a candidate as a real index on a benchmark database and times the statement without and
 * with it (E3, FR-10). This is the only class that changes a database, and it refuses any database
 * that is not marked for this benchmark (Table 3.12).
 */
public final class BenchmarkRunner {

    /** Name of the index while it is measured. Only one benchmark runs per database, see {@link BenchmarkTarget}. */
    static final String INDEX_NAME = "querydoctor_benchmark";

    private final PlanReader planReader = new PlanReader();

    private record Table(String name, String schema, boolean owned) {
    }

    /** Milliseconds of each timed run, and the number of rows that every run returned. */
    private record Times(List<Double> without, List<Double> with, long rows) {
    }

    /** Some planner or run work in a state of the index. */
    private interface Work<T> {
        T run() throws DatabaseException;
    }

    /** Drops what a benchmark that was stopped hard left behind. Only after {@link BenchmarkTarget#verify}. */
    public void removeLeftovers(DatabaseSession session) throws DatabaseException {
        List<String> leftovers = session.query("""
                SELECT quote_ident(n.nspname) || '.' || quote_ident(c.relname)
                FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                WHERE c.relkind = 'i' AND c.relname = ?""", row -> row.getString(1), INDEX_NAME);
        for (String index : leftovers) {
            session.execute("DROP INDEX " + index);
        }
        session.commit();
    }

    /**
     * Builds the index, then runs the statement {@code warmups} times in each state untimed and
     * {@code runs} times timed, alternating which state goes first. The index is dropped at the end,
     * also after a failure or a cancel.
     *
     * @param progress told the number of timed runs done, out of 2 × runs
     * @param problems receives a note when the index could not be removed
     */
    public BenchmarkMeasurement measure(DatabaseSession session, String plannableSql, IndexCandidate candidate,
            int runs, int warmups, IntConsumer progress, List<String> problems) throws DatabaseException {
        Table table = ownedTable(session, candidate);
        String index = table.schema() + "." + INDEX_NAME;

        session.execute(candidate.toDdl(table.name(), INDEX_NAME));
        session.commit();
        try {
            long size = session.query("SELECT pg_catalog.pg_relation_size(?::regclass)",
                    row -> row.getLong(1), index).get(0);
            ExecutionPlan with = inState(session, index, true, () -> planReader.read(session, plannableSql));
            ExecutionPlan without = inState(session, index, false, () -> planReader.read(session, plannableSql));
            boolean used = with.nodes().anyMatch(node -> node.indexName().equals(Optional.of(INDEX_NAME)));

            for (int i = 0; i < warmups; i++) {
                inState(session, index, false, () -> session.run(plannableSql));
                inState(session, index, true, () -> session.run(plannableSql));
            }
            Times times = time(session, plannableSql, index, runs, progress);
            return new BenchmarkMeasurement(candidate, Timing.of(times.without()), Timing.of(times.with()),
                    without.root().totalCost(), with.root().totalCost(), used, size, times.rows());
        } finally {
            if (!session.cleanUp("DROP INDEX IF EXISTS " + index)) {
                problems.add("The index " + index + " could not be removed. The next benchmark on this database "
                        + "removes it.");
            }
        }
    }

    private static Table ownedTable(DatabaseSession session, IndexCandidate candidate) throws DatabaseException {
        Table table = session.query("""
                SELECT quote_ident(n.nspname) || '.' || quote_ident(c.relname), quote_ident(n.nspname),
                       c.relowner = (SELECT oid FROM pg_catalog.pg_roles WHERE rolname = current_user)
                FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                WHERE c.oid = ?::oid""", row -> new Table(row.getString(1), row.getString(2), row.getBoolean(3)),
                candidate.relationOid()).stream().findFirst()
                .orElseThrow(() -> new DatabaseException(Kind.OTHER, "The table was dropped."));
        if (!table.owned()) {
            throw BenchmarkTarget.refused(
                    "The database user must own the table " + table.name() + " to build an index on it.");
        }
        return table;
    }

    /** The timed runs. The state that goes first alternates, so a warmer cache favors neither. */
    private static Times time(DatabaseSession session, String plannableSql, String index, int runs,
            IntConsumer progress) throws DatabaseException {
        List<Double> withoutMillis = new ArrayList<>();
        List<Double> withMillis = new ArrayList<>();
        long rows = -1;
        for (int round = 0; round < runs; round++) {
            for (int arm = 0; arm < 2; arm++) {
                boolean withIndex = (round + arm) % 2 != 0; // Rounds start alternately without and with.
                DatabaseSession.Execution execution =
                        inState(session, index, withIndex, () -> session.run(plannableSql));
                if (rows >= 0 && execution.rows() != rows) {
                    throw new DatabaseException(Kind.OTHER,
                            "The statement returned a different number of rows between runs, so the data "
                                    + "changed during the benchmark.");
                }
                rows = execution.rows();
                (withIndex ? withMillis : withoutMillis).add(execution.nanos() / 1e6);
                progress.accept(2 * round + arm + 1);
            }
        }
        return new Times(withoutMillis, withMillis, rows);
    }

    /**
     * Runs work with or without the index, then rolls back. Without it, the index is dropped inside
     * the transaction, so the planner cannot see it, and the rollback brings it back unchanged.
     */
    private static <T> T inState(DatabaseSession session, String index, boolean withIndex, Work<T> work)
            throws DatabaseException {
        T result;
        try {
            if (!withIndex) {
                session.execute("DROP INDEX " + index);
            }
            result = work.run();
        } catch (DatabaseException e) {
            try {
                session.rollback();
            } catch (DatabaseException ignored) {
                // The connection is lost too, but the first failure says why.
            }
            throw e;
        }
        session.rollback();
        return result;
    }
}
