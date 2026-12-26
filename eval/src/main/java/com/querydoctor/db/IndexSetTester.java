package com.querydoctor.db;

import com.querydoctor.model.benchmark.BenchmarkMeasurement.Timing;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Tests several indexes together, which the engine never does: other tools advise sets of indexes. Only for the
 * comparison in {@code eval/rivals}. The statements are files of this project, also some that the engine refuses.
 */
public final class IndexSetTester {

    private static final String PREFIX = "qd_compare_";

    private final PlanReader planReader = new PlanReader();

    /** Planner cost without and with all indexes of the set as hypothetical ones. */
    public record Estimate(double without, double with) {

        public double reduction() {
            return without <= 0 ? 0 : (without - with) / without;
        }
    }

    /** The times of every set, and the real size of every index. */
    public record Measured(Map<Set<AdvisedIndex>, Timing> times, Map<AdvisedIndex, Long> sizes) {

        public Measured {
            times = Map.copyOf(times);
            sizes = Map.copyOf(sizes);
        }
    }

    public Estimate estimate(DatabaseSession session, String sql, Set<AdvisedIndex> indexes) throws DatabaseException {
        String hypoPg = session.hypoPg().orElseThrow().schema();
        String reset = "SELECT " + hypoPg + ".hypopg_reset()";
        session.query(reset, row -> null);
        double without = planReader.read(session, sql).root().totalCost();
        for (AdvisedIndex index : indexes) {
            session.query("SELECT indexrelid FROM " + hypoPg + ".hypopg_create_index(?)", row -> null, index.ddl(""));
        }
        double with = planReader.read(session, sql).root().totalCost();
        session.query(reset, row -> null);
        return new Estimate(without, with);
    }

    /**
     * Builds every index of all sets once and times the statement with each set in turn. The others are dropped inside
     * a transaction that is rolled back, as in {@link BenchmarkRunner}. Each round starts with another set.
     * Call only after {@link BenchmarkTarget#verify}.
     */
    public Measured time(DatabaseSession session, String sql, List<Set<AdvisedIndex>> sets, int runs, int warmups)
            throws DatabaseException {
        removeLeftovers(session);
        Map<AdvisedIndex, String> names = new LinkedHashMap<>();
        sets.forEach(set -> set.forEach(index -> names.putIfAbsent(index, PREFIX + names.size())));
        try {
            Map<AdvisedIndex, Long> sizes = new HashMap<>();
            for (Map.Entry<AdvisedIndex, String> index : names.entrySet()) {
                session.execute(index.getKey().ddl(index.getValue()));
                sizes.put(index.getKey(), session.query("SELECT pg_catalog.pg_relation_size(?::regclass)",
                        row -> row.getLong(1), index.getValue()).get(0));
            }
            session.commit();

            Map<Set<AdvisedIndex>, List<Double>> millis = new LinkedHashMap<>();
            sets.forEach(set -> millis.put(set, new ArrayList<>()));
            long rows = -1;
            for (int round = -warmups; round < runs; round++) {
                for (int i = 0; i < sets.size(); i++) {
                    Set<AdvisedIndex> set = sets.get(Math.floorMod(round + i, sets.size()));
                    DatabaseSession.Execution run = runWith(session, sql, set, names);
                    if (rows >= 0 && rows != run.rows()) {
                        throw new DatabaseException(DatabaseException.Kind.OTHER, "The number of rows changed between runs.");
                    }
                    rows = run.rows();
                    if (round >= 0) {
                        millis.get(set).add(run.nanos() / 1e6);
                    }
                }
            }
            Map<Set<AdvisedIndex>, Timing> times = new HashMap<>();
            millis.forEach((set, values) -> times.put(set, Timing.of(values)));
            return new Measured(times, sizes);
        } finally {
            session.cleanUp("DROP INDEX IF EXISTS " + PREFIX + "none"
                    + String.join("", names.values().stream().map(name -> ", " + name).toList()));
        }
    }

    private DatabaseSession.Execution runWith(DatabaseSession session, String sql, Set<AdvisedIndex> set,
            Map<AdvisedIndex, String> names) throws DatabaseException {
        try {
            for (Map.Entry<AdvisedIndex, String> index : names.entrySet()) {
                if (!set.contains(index.getKey())) {
                    session.execute("DROP INDEX " + index.getValue());
                }
            }
            // Loads the catalog again after the drops, so that this work is in no timing.
            session.explain(sql);
            return session.run(sql);
        } finally {
            session.rollback();
        }
    }

    private static void removeLeftovers(DatabaseSession session) throws DatabaseException {
        for (String name : new TreeSet<>(session.query("SELECT relname FROM pg_catalog.pg_class WHERE relkind = 'i' "
                + "AND relname ~ ?", row -> row.getString(1), "^" + PREFIX + "[0-9]+$"))) {
            session.execute("DROP INDEX " + name);
        }
        session.commit();
    }
}
