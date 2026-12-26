package com.querydoctor.coordinator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStage;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.index.EvidenceLevel;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** A plain PostgreSQL 17 without HypoPG, which these tests may also freeze and stop. */
@Timeout(90)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OldServerIT {

    private static final PostgreSQLContainer SERVER = new PostgreSQLContainer("postgres:17-bookworm");
    private static final String SQL = "SELECT id FROM orders WHERE customer_id = 7 ORDER BY created_at DESC LIMIT 20";

    @BeforeAll
    static void start() throws Exception {
        SERVER.start();
        try (Connection connection = admin(); Statement statement = connection.createStatement()) {
            for (String sql : List.of(
                    "CREATE TABLE orders (id bigint PRIMARY KEY, customer_id int, created_at timestamptz)",
                    "INSERT INTO orders SELECT i, i % 40, now() - i * interval '1 minute' FROM generate_series(1, 50000) i",
                    "ANALYZE orders", "CREATE ROLE reader LOGIN PASSWORD 'test-reader'",
                    "GRANT SELECT ON orders TO reader")) {
                statement.execute(sql);
            }
        }
    }

    @AfterAll
    static void stop() {
        SERVER.stop();
    }

    private static Connection admin() throws Exception {
        return DriverManager.getConnection(SERVER.getJdbcUrl(), SERVER.getUsername(), SERVER.getPassword());
    }

    private static AnalysisReport analyze(int seconds, AnalysisControl control) {
        AnalysisOptions d = AnalysisOptions.DEFAULTS;
        AnalysisOptions options = new AnalysisOptions(d.beamWidth(), d.maxKeyColumns(), d.plannerCallBudget(),
                d.noiseThreshold(), d.minRows(), d.sortLimitFactor(), Duration.ofSeconds(seconds));
        return new AnalysisCoordinator().analyze(
                new AnalysisRequest("r", SQL, List.of(), "old", 1, Optional.empty(), options),
                new ConnectionProfile("old", SERVER.getHost(), SERVER.getMappedPort(5432), SERVER.getDatabaseName(),
                        "reader", "test-reader", "public"), control);
    }

    @Test
    @Order(1)
    void anOlderVersionWorksWithAWarning() {
        AnalysisReport report = analyze(30, new AnalysisControl(stage -> { }));
        assertEquals(AnalysisStatus.PARTIAL, report.status(), "without HypoPG nothing is tested");
        assertEquals(Optional.empty(), report.problem());
        assertTrue(report.database().orElseThrow().serverVersion().startsWith("17."));
        assertTrue(report.limitations().stream().anyMatch(l -> l.contains("runs PostgreSQL 17.")
                && l.contains("only with PostgreSQL 18")), report.limitations().toString());
        assertEquals("CREATE INDEX ON orders (customer_id, created_at DESC)",
                report.recommendations().get(0).candidate().toDdl());
        assertEquals(EvidenceLevel.E1_HEURISTIC, report.recommendations().get(0).evidenceLevel());
    }

    private interface Disturbance {
        void run() throws Exception;
    }

    /** Starts an analysis that waits for a lock, does something to the server, and returns the report. */
    private static AnalysisReport disturbed(int seconds, Disturbance disturbance) throws Exception {
        Connection connection = admin();
        try {
            connection.setAutoCommit(false);
            connection.createStatement().execute("LOCK TABLE orders IN ACCESS EXCLUSIVE MODE");
            CountDownLatch reading = new CountDownLatch(1);
            CompletableFuture<AnalysisReport> report = CompletableFuture.supplyAsync(() -> analyze(seconds,
                    new AnalysisControl(stage -> {
                        if (stage == AnalysisStage.READ_CATALOG) {
                            reading.countDown();
                        }
                    })));
            assertTrue(reading.await(20, TimeUnit.SECONDS));
            Thread.sleep(300); // The engine now waits for the lock.
            disturbance.run();
            // Well under a minute, although the server never answers.
            return report.get(seconds + 15, TimeUnit.SECONDS);
        } finally {
            connection.abort(Runnable::run); // Unlike close(), this does not talk to the server.
        }
    }

    /** As with a lost network: the connection stays open, but nothing ever comes back. */
    @Test
    @Order(2)
    void aFrozenServerRunsIntoTheDeadline() throws Exception {
        String id = SERVER.getContainerId();
        try {
            AnalysisReport report = disturbed(4, () -> SERVER.getDockerClient().pauseContainerCmd(id).exec());
            assertEquals(AnalysisStatus.FAILED, report.status());
            assertTrue(report.problem().orElseThrow().message().contains("longer than allowed"),
                    report.problem().toString());
        } finally {
            SERVER.getDockerClient().unpauseContainerCmd(id).exec();
        }
        assertEquals(Optional.empty(), analyze(30, new AnalysisControl(stage -> { })).problem());
    }

    @Test
    @Order(3)
    void aServerThatStopsDuringAnAnalysisIsNamed() throws Exception {
        AnalysisReport report = disturbed(30,
                () -> SERVER.getDockerClient().killContainerCmd(SERVER.getContainerId()).exec());
        assertEquals(AnalysisStatus.PARTIAL, report.status());
        assertEquals(List.of(), report.recommendations());
        assertEquals("The database cannot be reached or closed the connection.",
                report.problem().orElseThrow().message());
    }
}
