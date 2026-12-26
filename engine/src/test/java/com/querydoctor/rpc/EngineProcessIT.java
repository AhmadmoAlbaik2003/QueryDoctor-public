package com.querydoctor.rpc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.db.TestDatabase;
import com.querydoctor.model.analysis.AnalysisStage;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Runs the packaged engine as the extension does: as a child process. */
@Timeout(90)
class EngineProcessIT {

    private static final String SQL = """
            SELECT id, total_amount, created_at FROM orders
            WHERE customer_id = 128 AND status = 'hidden-value'
              AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
            ORDER BY created_at DESC LIMIT 20""";
    private static final ConnectionProfile PROFILE = TestDatabase.reader("qd_small");

    @TempDir
    private Path folder;
    private final List<Process> started = new ArrayList<>();

    @AfterEach
    void killAll() throws Exception {
        for (Process process : started) {
            process.destroyForcibly().waitFor();
        }
    }

    private Path log() {
        return folder.resolve("engine.log");
    }

    private Process start() throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        // The engine counts for the coverage too, when these tests are measured.
        ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .filter(argument -> argument.startsWith("-javaagent:") && argument.contains("jacoco"))
                .forEach(command::add);
        command.addAll(List.of("-jar", "target/querydoctor.jar", "--stdio"));
        Process process = new ProcessBuilder(command).redirectError(log().toFile()).start();
        started.add(process);
        return process;
    }

    private static TestClient connect(Process process) throws Exception {
        TestClient client = new TestClient(process.getInputStream(), process.getOutputStream());
        client.initialize();
        return client;
    }

    /** Server processes of the engine that still exist. */
    private static long sessions(Statement statement) throws Exception {
        statement.execute("SELECT pg_stat_clear_snapshot()"); // A transaction sees a frozen list otherwise.
        try (ResultSet rows = statement.executeQuery("""
                SELECT count(*) FROM pg_stat_activity
                WHERE application_name = 'QueryDoctor' AND datname = 'qd_small'""")) {
            rows.next();
            return rows.getLong(1);
        }
    }

    private static void assertNoSessions(Statement statement) throws Exception {
        for (int i = 0; i < 50 && sessions(statement) > 0; i++) {
            Thread.sleep(100);
        }
        assertEquals(0, sessions(statement));
    }

    private interface WhileBlocked {
        void run(Statement admin) throws Exception;
    }

    /** Locks the table, so that the engine has to wait while it reads the catalog. */
    private static void whileTheDatabaseBlocks(WhileBlocked test) throws Exception {
        try (Connection connection = TestDatabase.adminConnection("qd_small");
                Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            statement.execute("LOCK TABLE orders IN ACCESS EXCLUSIVE MODE");
            test.run(statement);
        }
    }

    @Test
    void aFullAnalysisOverTheRealProcess() throws Exception {
        Process engine = start();
        TestClient client = connect(engine);

        client.request(1, "connection/test", TestClient.profile(PROFILE));
        JsonNode database = client.reply().path("result");
        assertTrue(database.path("serverVersion").asText().startsWith("18."));
        assertEquals("1.4.6", database.path("hypoPgVersion").asText());

        client.request(2, "analysis/run", TestClient.analysis(PROFILE, SQL.replace("hidden-value", "PAID")));
        JsonNode report = client.reply().path("result");
        assertEquals("COMPLETED", report.path("status").asText(), report.toString());
        assertEquals(AnalysisStage.values().length, client.progress.size());
        JsonNode best = report.path("recommendations").path(0);
        assertEquals("CREATE INDEX ON orders (customer_id, status, created_at DESC);",
                best.path("candidate").path("ddl").asText());
        assertEquals("E2_HYPOTHETICAL", best.path("evidenceLevel").asText());
        assertTrue(best.path("evaluation").path("reduction").asDouble() > 0.95);
        assertEquals("Limit", report.path("baseline").path("root").path("nodeType").asText());
        assertEquals(6, report.path("metrics").path("plannerCalls").asInt());

        engine.getOutputStream().close();
        assertTrue(engine.waitFor(5, TimeUnit.SECONDS));
        assertEquals(0, engine.exitValue());
    }

    @Test
    void secretsStayOutOfTheLogAndTheProcessList() throws Exception {
        Process engine = start();
        TestClient client = connect(engine);
        client.request(1, "analysis/run", TestClient.analysis(PROFILE, SQL));
        client.reply();
        client.request(2, "analysis/run", TestClient.analysis(PROFILE, "SELECT id FROM orders WHERE id = 'hidden'"));
        client.reply();
        ObjectNode wrong = TestClient.profile(PROFILE);
        ((ObjectNode) wrong.get("profile")).put("password", "hidden-password");
        client.request(3, "connection/test", wrong);
        JsonNode refused = client.reply();
        assertEquals("The database refused the user name or password.",
                refused.path("error").path("message").asText());

        String text = Files.readString(log());
        assertEquals(3, text.lines().count(), text);
        assertFalse(text.contains("hidden") || text.contains(PROFILE.password()) || text.contains("orders"), text);
        assertFalse(engine.info().commandLine().orElse("").contains(PROFILE.password()));
    }

    @Test
    void cancelFreesTheBlockedConnection() throws Exception {
        TestClient client = connect(start());
        whileTheDatabaseBlocks(admin -> {
            client.request("x", "analysis/run", TestClient.analysis(PROFILE, SQL));
            client.awaitStage("READ_CATALOG");
            Thread.sleep(300);
            client.cancel("x");
            assertEquals("CANCELLED", client.reply().path("result").path("status").asText());
            assertNoSessions(admin);
        });
        client.request("y", "analysis/run", TestClient.analysis(PROFILE, SQL));
        assertEquals("COMPLETED", client.reply().path("result").path("status").asText());
    }

    @Test
    void aBlockedDatabaseRunsIntoTheDeadline() throws Exception {
        TestClient client = connect(start());
        whileTheDatabaseBlocks(admin -> {
            ObjectNode params = TestClient.analysis(PROFILE, SQL);
            params.putObject("options").put("deadlineSeconds", 2);
            client.request(1, "analysis/run", params);
            JsonNode report = client.reply().path("result");
            assertEquals("FAILED", report.path("status").asText());
            assertTrue(report.path("problem").path("message").asText().contains("longer than allowed"));
            assertEquals(0, report.path("findings").size());
            assertNoSessions(admin);
        });
    }

    @Test
    void closingTheStreamEndsARunningAnalysis() throws Exception {
        Process engine = start();
        TestClient client = connect(engine);
        whileTheDatabaseBlocks(admin -> {
            client.request(1, "analysis/run", TestClient.analysis(PROFILE, SQL));
            client.awaitStage("READ_CATALOG");
            engine.getOutputStream().close(); // This also happens when VS Code crashes.
            assertTrue(engine.waitFor(6, TimeUnit.SECONDS));
            assertNoSessions(admin);
        });
    }

    /** Live objects of the engine in bytes. Asking for them collects the garbage first. */
    private static long liveBytes(Process engine) throws Exception {
        String histogram = jcmd(engine, "GC.class_histogram");
        String total = histogram.lines().filter(line -> line.startsWith("Total")).findFirst().orElseThrow();
        return Long.parseLong(total.strip().split("\\s+")[2]);
    }

    private static String jcmd(Process engine, String command) throws Exception {
        Process jcmd = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "jcmd").toString(),
                String.valueOf(engine.pid()), command).redirectErrorStream(true).start();
        return new String(jcmd.getInputStream().readAllBytes());
    }

    /** A day of work with one engine: nothing may add up (NFR-03). */
    @Test
    void manyAnalysesInARowLeaveNothingBehind() throws Exception {
        Process engine = start();
        TestClient client = connect(engine);
        String sql = SQL.replace("hidden-value", "PAID");
        long bytes = 0;
        long threads = 0;
        int cancelled = 0;
        for (int i = 1; i <= 200; i++) {
            client.request(i, "analysis/run", TestClient.analysis(PROFILE, sql));
            if (i % 5 == 0) {
                client.progress.clear();
                client.awaitStage(List.of("CONNECT", "READ_PLAN", "TEST_CANDIDATES").get(i / 5 % 3));
                client.cancel(i);
            }
            JsonNode report = client.reply().path("result");
            String status = report.path("status").asText();
            // A cancel may come too late, but every other analysis must be complete.
            assertTrue(status.equals("COMPLETED") || i % 5 == 0 && status.equals("CANCELLED"), i + ": " + report);
            cancelled += status.equals("CANCELLED") ? 1 : 0;
            if (i == 50) {
                bytes = liveBytes(engine);
                threads = jcmd(engine, "Thread.print").lines().filter(line -> line.startsWith("\"")).count();
            }
        }
        assertTrue(cancelled >= 10, "cancelled: " + cancelled);
        long grown = liveBytes(engine) - bytes;
        assertTrue(bytes > 1_000_000 && grown < 3_000_000, "live bytes " + bytes + ", grown by " + grown);
        long now = jcmd(engine, "Thread.print").lines().filter(line -> line.startsWith("\"")).count();
        assertTrue(threads > 5 && now <= threads + 5, "threads: " + threads + ", then " + now);
        try (Connection connection = TestDatabase.adminConnection("qd_small");
                Statement statement = connection.createStatement()) {
            assertNoSessions(statement);
        }
    }

    @Test
    void aKilledEngineLeavesNoSessionAndANewOneWorks() throws Exception {
        Process engine = start();
        TestClient client = connect(engine);
        whileTheDatabaseBlocks(admin -> {
            client.request(1, "analysis/run", TestClient.analysis(PROFILE, SQL));
            client.awaitStage("READ_CATALOG");
            Thread.sleep(300);
            assertEquals(1, sessions(admin));
            engine.destroyForcibly().waitFor();
            assertNoSessions(admin); // Although the table is still locked.
        });
        TestClient next = connect(start());
        next.request(1, "analysis/run", TestClient.analysis(PROFILE, SQL));
        assertEquals("COMPLETED", next.reply().path("result").path("status").asText());
    }
}
