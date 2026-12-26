package com.querydoctor.coordinator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.db.TestDatabase;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.benchmark.BenchmarkMeasurement;
import com.querydoctor.model.benchmark.BenchmarkReport;
import com.querydoctor.model.benchmark.BenchmarkRequest;
import com.querydoctor.model.benchmark.BenchmarkResult;
import com.querydoctor.model.index.EvidenceLevel;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Real indexes on a benchmark database (FR-10), and every database the benchmark must refuse. */
class BenchmarkIT {

    private static final String RUNNING_QUERY = """
            SELECT id, total_amount, created_at FROM orders
            WHERE customer_id = 128 AND status = 'PAID'
              AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
            ORDER BY created_at DESC LIMIT 20""";
    private static final String BEST = "(customer_id, status, created_at DESC)";

    private static BenchmarkRequest request(String id, int runs, List<String> keys) {
        AnalysisRequest analysis = new AnalysisRequest(
                "b1", RUNNING_QUERY, List.of(), "bench", 0, Optional.empty(), AnalysisOptions.DEFAULTS);
        return new BenchmarkRequest(analysis, id, runs, 1, keys, Duration.ofSeconds(120));
    }

    private static BenchmarkReport run(BenchmarkRequest request, ConnectionProfile profile) {
        return new AnalysisCoordinator().benchmark(request, profile, new AnalysisControl(stage -> { }),
                (done, total) -> { });
    }

    @Test
    void measuresTheBestIndexAsRealIndexAndDropsIt() throws Exception {
        List<String> before = indexes();
        BenchmarkReport report = run(request(TestDatabase.BENCH_ID, 5, List.of(BEST)), TestDatabase.benchOwner());

        assertEquals(AnalysisStatus.COMPLETED, report.status(), report.problem().toString());
        assertEquals(1, report.results().size());
        BenchmarkResult result = report.results().get(0);
        BenchmarkMeasurement m = result.measurement();
        assertEquals(BEST, result.recommendation().candidate().keyList());
        assertEquals(EvidenceLevel.E3_BENCHMARKED, result.recommendation().evidenceLevel());
        assertTrue(m.indexUsed());
        assertEquals(5, m.without().runs());
        assertEquals(5, m.with().runs());
        assertTrue(m.costWith() < m.costWithout());
        assertTrue(m.measuredReduction() > 0.5, "the index should make the query much faster");
        assertTrue(m.sizeBytes() > 0);
        assertEquals(Optional.of(true), result.directionAgrees(0.02));
        assertEquals(before, indexes(), "the benchmark must leave the indexes as they were");
    }

    @Test
    void measuresEveryRecommendationWhenNoneIsNamed() {
        BenchmarkReport report = run(request(TestDatabase.BENCH_ID, 2, List.of()), TestDatabase.benchOwner());
        assertEquals(AnalysisStatus.COMPLETED, report.status());
        assertEquals(report.analysis().orElseThrow().recommendations().size(), report.results().size());
        assertFalse(report.results().isEmpty());
    }

    @Test
    void theTableTellsEqualKeysOfTwoTablesApart() {
        BenchmarkReport right = run(request(TestDatabase.BENCH_ID, 1, List.of("orders " + BEST)),
                TestDatabase.benchOwner());
        assertEquals(1, right.results().size());
        BenchmarkReport wrong = run(request(TestDatabase.BENCH_ID, 1, List.of("customers " + BEST)),
                TestDatabase.benchOwner());
        assertTrue(wrong.results().isEmpty());
    }

    @Test
    void namesAnIndexThatIsNotRecommended() {
        BenchmarkReport report = run(request(TestDatabase.BENCH_ID, 2, List.of("(total_amount)")),
                TestDatabase.benchOwner());
        assertEquals(AnalysisStatus.COMPLETED, report.status());
        assertTrue(report.results().isEmpty());
        assertTrue(report.limitations().get(0).contains("(total_amount)"));
    }

    @Test
    void removesAnIndexLeftByAStoppedBenchmark() throws Exception {
        TestDatabase.admin("qd_bench", "CREATE INDEX querydoctor_benchmark ON orders (status)");
        BenchmarkReport report = run(request(TestDatabase.BENCH_ID, 1, List.of(BEST)), TestDatabase.benchOwner());
        assertEquals(AnalysisStatus.COMPLETED, report.status());
        assertFalse(indexes().stream().anyMatch(name -> name.startsWith("querydoctor")));
    }

    @Test
    void theAnalysisGetsOnlyTheTimeOfTheBenchmark() {
        BenchmarkRequest usual = request(TestDatabase.BENCH_ID, 1, List.of(BEST));
        BenchmarkRequest shorter = new BenchmarkRequest(usual.analysis(), usual.benchmarkId(), 1, 0, usual.keys(),
                Duration.ofSeconds(20));
        BenchmarkReport report = run(shorter, TestDatabase.benchOwner());
        assertEquals(AnalysisStatus.COMPLETED, report.status());
        Duration given = report.analysis().orElseThrow().request().options().deadline();
        assertTrue(given.compareTo(shorter.deadline()) < 0, given.toString());
    }

    @Test
    void refusesADatabaseWithoutTheMark() throws Exception {
        assertRefused(run(request(TestDatabase.BENCH_ID, 1, List.of()), TestDatabase.reader("qd_small")),
                "not a benchmark database");
    }

    @Test
    void refusesAnotherBenchmarkId() throws Exception {
        assertRefused(run(request("other-id", 1, List.of()), TestDatabase.benchOwner()), "does not match");
    }

    @Test
    void refusesAnIdThatCouldNotBeAMark() throws Exception {
        assertRefused(run(request("x' OR '1", 1, List.of()), TestDatabase.benchOwner()), "only have letters");
    }

    @Test
    void refusesAUserThatDoesNotOwnTheDatabase() throws Exception {
        TestDatabase.admin("qd_bench", "GRANT SELECT ON ALL TABLES IN SCHEMA public TO qd_reader");
        assertRefused(run(request(TestDatabase.BENCH_ID, 1, List.of()), TestDatabase.reader("qd_bench")),
                "must own");
    }

    @Test
    void refusesASuperuser() throws Exception {
        assertRefused(run(request(TestDatabase.BENCH_ID, 1, List.of()), TestDatabase.superuser("qd_bench")),
                "superuser");
    }

    @Test
    void cancelDuringTheRunsStillDropsTheIndex() throws Exception {
        List<String> before = indexes();
        AnalysisControl control = new AnalysisControl(stage -> { });
        CountDownLatch running = new CountDownLatch(1);
        AtomicReference<BenchmarkReport> report = new AtomicReference<>();
        Thread thread = new Thread(() -> report.set(new AnalysisCoordinator().benchmark(
                request(TestDatabase.BENCH_ID, 200, List.of(BEST)), TestDatabase.benchOwner(), control,
                (done, total) -> running.countDown())));
        thread.start();
        assertTrue(running.await(60, TimeUnit.SECONDS));
        control.cancel();
        thread.join(30_000);

        assertEquals(AnalysisStatus.CANCELLED, report.get().status());
        assertEquals(before, indexes());
    }

    @Test
    void aSecondBenchmarkIsRefusedWhileOneRunsAndTheFirstGoesOn() throws Exception {
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch tried = new CountDownLatch(1);
        AtomicReference<BenchmarkReport> first = new AtomicReference<>();
        Thread thread = new Thread(() -> first.set(new AnalysisCoordinator().benchmark(
                request(TestDatabase.BENCH_ID, 3, List.of(BEST)), TestDatabase.benchOwner(),
                new AnalysisControl(stage -> { }), (done, total) -> {
                    running.countDown();
                    try {
                        tried.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                })));
        thread.start();
        assertTrue(running.await(60, TimeUnit.SECONDS));
        BenchmarkReport second = run(request(TestDatabase.BENCH_ID, 1, List.of(BEST)), TestDatabase.benchOwner());
        tried.countDown();
        thread.join(60_000);

        assertEquals(AnalysisStatus.FAILED, second.status());
        assertTrue(second.problem().orElseThrow().message().contains("Another benchmark is running"));
        assertEquals(AnalysisStatus.COMPLETED, first.get().status(), "the second one must not remove its index");
        assertEquals(1, first.get().results().size());
    }

    @Test
    void aTableOfSomeoneElseIsNotTouched() throws Exception {
        List<String> before = indexes();
        TestDatabase.admin("qd_bench", "ALTER TABLE orders OWNER TO postgres", "GRANT SELECT ON orders TO qd_bench");
        try {
            BenchmarkReport report = run(request(TestDatabase.BENCH_ID, 1, List.of(BEST)), TestDatabase.benchOwner());
            assertEquals(AnalysisStatus.FAILED, report.status());
            assertTrue(report.problem().orElseThrow().message().contains("own"), report.problem().toString());
            assertTrue(report.results().isEmpty());
            assertEquals(before, indexes());
        } finally {
            TestDatabase.admin("qd_bench", "ALTER TABLE orders OWNER TO qd_bench");
        }
    }

    /** The server ends the session during the second index, so the first result is all there is. */
    @Test
    void aConnectionLostBetweenTwoIndexesKeepsTheFirstResultAndNoIndex() throws Exception {
        boolean[] ended = {false};
        BenchmarkReport report = new AnalysisCoordinator().benchmark(
                request(TestDatabase.BENCH_ID, 3, List.of()), TestDatabase.benchOwner(),
                new AnalysisControl(stage -> { }), (done, total) -> {
                    assertTrue(total > 6, "this test needs two recommendations");
                    if (done == 7 && !ended[0]) {
                        ended[0] = true;
                        try {
                            TestDatabase.admin("postgres", "SELECT pg_terminate_backend(pid) FROM pg_stat_activity "
                                    + "WHERE datname = 'qd_bench' AND application_name = 'QueryDoctor'");
                        } catch (SQLException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                });
        assertEquals(AnalysisStatus.PARTIAL, report.status());
        assertEquals("The database cannot be reached or closed the connection.",
                report.problem().orElseThrow().message());
        assertEquals(1, report.results().size());
        assertFalse(report.limitations().stream().anyMatch(l -> l.contains("could not be removed")),
                report.limitations().toString());
        assertFalse(indexes().contains("querydoctor_benchmark"), "a new session must drop it");
    }

    private static void assertRefused(BenchmarkReport report, String reason) throws SQLException {
        assertEquals(AnalysisStatus.FAILED, report.status());
        assertTrue(report.problem().orElseThrow().message().contains(reason), report.problem().toString());
        assertTrue(report.analysis().isEmpty(), "a refused database is not analyzed");
        assertFalse(indexes().stream().anyMatch(name -> name.startsWith("querydoctor")));
    }

    private static List<String> indexes() throws SQLException {
        List<String> names = new ArrayList<>();
        try (Connection connection = TestDatabase.adminConnection("qd_bench");
                ResultSet rows = connection.createStatement().executeQuery(
                        "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' ORDER BY 1")) {
            while (rows.next()) {
                names.add(rows.getString(1));
            }
        }
        return names;
    }
}
