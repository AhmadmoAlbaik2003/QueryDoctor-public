package com.querydoctor.db;

import static com.querydoctor.db.FakeDatabase.plan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.DatabaseException.Kind;
import com.querydoctor.model.SampleReports;
import com.querydoctor.model.benchmark.BenchmarkMeasurement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The only code that changes a database: it must refuse in time and always clean up (FR-10). */
class BenchmarkRunnerTest {

    private static final String INDEX = "public.querydoctor_benchmark";

    private final FakeDatabase server = new FakeDatabase();
    private final List<Integer> progress = new ArrayList<>();
    private final List<String> problems = new ArrayList<>();
    private boolean indexThere;

    @BeforeEach
    void aBenchmarkDatabase() {
        target("querydoctor-benchmark:id", true, false, false);
        server.rows("pg_try_advisory_lock", new Object[] {true});
        server.rows("c.relowner", new Object[] {"public.orders", "public", true});
        server.rows("pg_relation_size", new Object[] {8192L});
        server.on("CREATE INDEX", () -> {
            indexThere = true;
            return List.of();
        });
        server.on("DROP INDEX " + INDEX, () -> {
            indexThere = false;
            return List.of();
        });
        server.on("ROLLBACK", () -> {
            indexThere = true;
            return List.of();
        });
        runs(() -> List.of(new Object[] {1}, new Object[] {2}));
    }

    /** What the statement answers when it runs. Its EXPLAIN holds the same text, so that comes after. */
    private void runs(FakeDatabase.Answer answer) {
        server.on("SELECT id", answer);
        server.on("EXPLAIN", () -> List.<Object[]>of(
                indexThere ? plan(10, "querydoctor_benchmark") : plan(1000, null)));
    }

    private void target(String mark, boolean owner, boolean superuser, boolean standby) {
        server.rows("pg_is_in_recovery", new Object[] {mark, owner, superuser, standby});
    }

    // ---- Which database ----

    private void assertRefused(String id, String reason) throws DatabaseException {
        DatabaseSession session = server.ready();
        DatabaseException e = assertThrows(DatabaseException.class,
                () -> BenchmarkTarget.verify(session, id));
        assertEquals(Kind.REFUSED, e.kind());
        assertTrue(e.getMessage().contains(reason), e.getMessage());
        assertFalse(server.ran("CREATE") || server.ran("DROP") || server.ran("COMMIT"), server.log().toString());
    }

    @Test
    void theRightDatabaseIsAcceptedAndLocked() throws Exception {
        BenchmarkTarget.verify(server.ready(), "id");
        assertTrue(server.ran("pg_try_advisory_lock"));
    }

    @Test
    void everythingElseIsRefusedBeforeAnyChange() throws Exception {
        assertRefused("", "only have letters");
        assertRefused("a".repeat(65), "at most 64");
        target(null, true, false, false);
        assertRefused("id", "not a benchmark database");
        target("Our shop, see querydoctor-benchmark:id", true, false, false);
        assertRefused("id", "not a benchmark database");
        target("querydoctor-benchmark:id2", true, false, false);
        assertRefused("id", "does not match");
        target("querydoctor-benchmark:id", true, true, false);
        assertRefused("id", "superuser");
        target("querydoctor-benchmark:id", false, false, false);
        assertRefused("id", "must own");
        target("querydoctor-benchmark:id", true, false, true);
        assertRefused("id", "standby");
    }

    @Test
    void aSecondBenchmarkAtTheSameTimeIsRefused() throws Exception {
        server.rows("pg_try_advisory_lock", new Object[] {false});
        assertRefused("id", "Another benchmark is running");
    }

    @Test
    void everyLeftoverIsRemoved() throws Exception {
        server.rows("c.relkind = 'i'", new Object[] {"a.querydoctor_benchmark"}, new Object[] {"b.querydoctor_benchmark"});
        new BenchmarkRunner().removeLeftovers(server.ready());
        assertEquals(List.of("DROP INDEX a.querydoctor_benchmark", "DROP INDEX b.querydoctor_benchmark", "COMMIT"),
                server.log().subList(1, server.log().size()));
    }

    // ---- Measuring ----

    private BenchmarkMeasurement measure(int runs, int warmups) throws DatabaseException {
        return new BenchmarkRunner().measure(server.ready(), "SELECT id FROM orders", SampleReports.BEST, runs, warmups,
                progress::add, problems);
    }

    private void assertCleanedUp() {
        List<String> log = server.log();
        assertEquals(List.of("ROLLBACK", "DROP INDEX IF EXISTS " + INDEX, "COMMIT"),
                log.subList(log.size() - 3, log.size()));
    }

    @Test
    void theIndexIsBuiltMeasuredAndDropped() throws Exception {
        BenchmarkMeasurement m = measure(4, 2);
        assertEquals(1, FakeDatabase.count(server.log(), line -> line.equals(
                "CREATE INDEX querydoctor_benchmark ON public.orders (customer_id, status, created_at DESC)")));
        assertEquals(4, m.without().runs());
        assertEquals(4, m.with().runs());
        assertEquals(1000, m.costWithout());
        assertEquals(10, m.costWith());
        assertTrue(m.indexUsed());
        assertEquals(2, m.rows());
        assertEquals(IntStream.rangeClosed(1, 8).boxed().toList(), progress);
        assertEquals(List.of(), problems);
        assertCleanedUp();
    }

    /** The state that goes first changes every round, so that a slow drift hits both states. */
    @Test
    void theOrderOfTheTwoStatesAlternates() throws Exception {
        List<Boolean> states = new ArrayList<>();
        runs(() -> {
            states.add(indexThere);
            return List.<Object[]>of(new Object[] {1});
        });
        measure(3, 0);
        assertEquals(List.of(false, true, true, false, false, true), states);
    }

    @Test
    void aTableThatIsGoneOrNotOwnedIsNotTouched() throws Exception {
        server.rows("c.relowner");
        assertEquals(Kind.OTHER, assertThrows(DatabaseException.class, () -> measure(1, 0)).kind());
        server.rows("c.relowner", new Object[] {"public.orders", "public", false});
        assertEquals(Kind.REFUSED, assertThrows(DatabaseException.class, () -> measure(1, 0)).kind());
        assertFalse(server.ran("CREATE INDEX") || server.ran("DROP INDEX"));
    }

    @Test
    void dataThatChangesDuringTheRunsEndsTheBenchmark() {
        int[] runs = {0};
        runs(() -> runs[0]++ < 3 ? List.<Object[]>of(new Object[] {1}) : List.of());
        DatabaseException e = assertThrows(DatabaseException.class, () -> measure(5, 0));
        assertTrue(e.getMessage().contains("different number of rows"), e.getMessage());
        assertEquals(3, progress.size());
        assertCleanedUp();
    }

    @Test
    void aFailureDuringTheRunsStillDropsTheIndex() {
        runs(() -> {
            throw new SQLException("driver-text", "57014");
        });
        assertEquals(Kind.TIMEOUT, assertThrows(DatabaseException.class, () -> measure(1, 1)).kind());
        assertCleanedUp();
    }

    /** The driver closes the connection then, so the rollback fails too. It must not hide the reason. */
    @Test
    void aResultThatDoesNotFitInMemoryIsNamed() {
        for (Throwable reason : List.of(new OutOfMemoryError(), new SQLException("driver-text", "53200",
                new OutOfMemoryError()))) {
            runs(() -> {
                server.fail("ROLLBACK", "08003");
                server.fail("DROP INDEX IF EXISTS", "08003");
                if (reason instanceof SQLException e) {
                    throw e;
                }
                throw (Error) reason;
            });
            DatabaseException e = assertThrows(DatabaseException.class, () -> measure(1, 1));
            assertTrue(e.getMessage().contains("result of the statement is too large"), e.getMessage());
            aBenchmarkDatabase();
        }
        assertEquals(2, problems.size());
    }

    @Test
    void anIndexThatCannotBeDroppedIsReported() throws Exception {
        server.fail("DROP INDEX IF EXISTS", "55P03");
        measure(1, 0);
        assertEquals(1, problems.size());
        assertTrue(problems.get(0).contains(INDEX + " could not be removed"), problems.get(0));
    }
}
