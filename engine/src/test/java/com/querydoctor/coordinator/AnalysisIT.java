package com.querydoctor.coordinator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.db.TestDatabase;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStage;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.DroppedCandidate.Reason;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.index.EvidenceLevel;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.model.index.Recommendation.Confidence;
import com.querydoctor.model.plan.EvidenceKind;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.query.TypedParameter;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The whole engine against a real PostgreSQL 18, with and without HypoPG. */
class AnalysisIT {

    private static final String RUNNING_QUERY = """
            SELECT id, total_amount, created_at FROM orders
            WHERE customer_id = 128 AND status = 'PAID'
              AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
            ORDER BY created_at DESC LIMIT 20""";
    private static final String BEST = "CREATE INDEX ON orders (customer_id, status, created_at DESC)";

    @BeforeAll
    static void addDatabases() throws Exception {
        TestDatabase.admin("postgres", "CREATE DATABASE qd_schemas", "CREATE DATABASE qd_no_rights");
        TestDatabase.admin("qd_schemas",
                "CREATE SCHEMA \"Ext\"", "CREATE EXTENSION hypopg SCHEMA \"Ext\"", "CREATE SCHEMA app",
                "CREATE TABLE public.t (a int, b int)", "CREATE TABLE app.t (a int, b int)",
                "INSERT INTO app.t SELECT i, i % 7 FROM generate_series(1, 50000) i",
                "INSERT INTO public.t SELECT i, i % 7 FROM generate_series(1, 50000) i",
                "SELECT pg_stat_force_next_flush()", // Otherwise these rows count as changed after ANALYZE.
                "ANALYZE app.t", "ANALYZE public.t",
                "INSERT INTO app.t SELECT i, i FROM generate_series(1, 20000) i",
                "SELECT pg_stat_force_next_flush()",
                "CREATE TYPE public.mood AS ENUM ('good', 'bad')",
                "CREATE TABLE public.events (id int, \"timestamp\" int, m public.mood, code char(10))",
                "INSERT INTO public.events SELECT i, i, CASE WHEN i % 1000 = 0 THEN 'bad' ELSE 'good' END::public.mood, "
                        + "'c' || i FROM generate_series(1, 50000) i",
                "CREATE INDEX events_time ON public.events (\"timestamp\")", "ANALYZE public.events",
                "GRANT USAGE ON SCHEMA \"Ext\", app TO qd_reader",
                "GRANT SELECT ON public.t, app.t, public.events TO qd_reader");
        TestDatabase.admin("qd_no_rights",
                "CREATE EXTENSION hypopg", "REVOKE EXECUTE ON FUNCTION hypopg_reset() FROM PUBLIC",
                "CREATE TABLE t (a int)", "INSERT INTO t SELECT generate_series(1, 50000)",
                "ANALYZE t", "GRANT SELECT ON t TO qd_reader");
    }

    private static AnalysisRequest request(String sql, Optional<String> savedPlan, TypedParameter... parameters) {
        return new AnalysisRequest("r", sql, List.of(parameters), "test", 1, savedPlan, AnalysisOptions.DEFAULTS);
    }

    private static AnalysisReport analyze(ConnectionProfile profile, AnalysisRequest request) {
        return new AnalysisCoordinator().analyze(request, profile, new AnalysisControl(stage -> { }));
    }

    private static AnalysisReport analyze(String database, String sql, TypedParameter... parameters) {
        return analyze(TestDatabase.reader(database), request(sql, Optional.empty(), parameters));
    }

    private static List<String> ddl(AnalysisReport report) {
        return report.recommendations().stream().map(r -> r.candidate().toDdl()).toList();
    }

    private static List<String> rules(AnalysisReport report) {
        return report.findings().stream().map(PlanFinding::ruleId).toList();
    }

    private static String savedPlan(String name) throws Exception {
        try (InputStream in = AnalysisIT.class.getResourceAsStream("/plans/" + name + ".json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // ---- Completed ----

    @Test
    void theRunningQueryIsCompletedWithTestedIndexes() {
        AnalysisReport report = analyze("qd_small", RUNNING_QUERY);

        assertEquals(AnalysisStatus.COMPLETED, report.status(), report.problem().toString());
        assertEquals(List.of("SortUnderLimit", "SeqScanSelectiveFilter"), rules(report));
        assertEquals(List.of(BEST, "CREATE INDEX ON orders (customer_id, created_at DESC)",
                "CREATE INDEX ON orders (status, created_at DESC)"), ddl(report));
        for (Recommendation recommendation : report.recommendations()) {
            CandidateEvaluation evaluation = recommendation.evaluation().orElseThrow();
            assertEquals(EvidenceLevel.E2_HYPOTHETICAL, recommendation.evidenceLevel());
            assertEquals(Confidence.MEDIUM, recommendation.confidence());
            assertTrue(evaluation.reduction().orElseThrow() > 0.95);
            assertTrue(evaluation.estimatedSizeBytes().orElseThrow() > 1_000_000);
            assertEquals(report.baseline().orElseThrow().root().totalCost(),
                    evaluation.baselineRootCost().orElseThrow());
        }
        assertEquals(6, report.metrics().plannerCalls()); // P + 3 of Section 3.7.3.1
        assertEquals(List.of(AnalysisStage.values()), List.copyOf(report.metrics().stageTimes().keySet()));
        assertEquals(Optional.of("1.4.6"), report.database().orElseThrow().hypoPgVersion());
        assertTrue(report.dropped().stream().allMatch(d -> !d.detail().isBlank()));
    }

    @Test
    void sampleValuesAreUsedAndMentioned() {
        AnalysisReport report = analyze("qd_small", RUNNING_QUERY.replace("128", "$1"),
                new TypedParameter("bigint", "128"));
        assertEquals(AnalysisStatus.COMPLETED, report.status());
        assertEquals(BEST, ddl(report).get(0));
        assertTrue(report.recommendations().get(0).warnings().get(0).contains("sample values"));
        assertTrue(report.limitations().get(0).contains("generic plan"));
    }

    @Test
    void anIndexThatThePlannerIgnoresIsNotRecommended() {
        AnalysisReport report = analyze("qd_small", "SELECT id FROM orders WHERE total_amount > 0");
        assertEquals(AnalysisStatus.COMPLETED, report.status());
        assertEquals(List.of(), report.recommendations());
        assertEquals(List.of(Reason.NO_SHOWN_BENEFIT), report.dropped().stream().map(d -> d.reason()).toList());
    }

    @Test
    void aQueryThatNeedsNothingGetsNothing() {
        AnalysisReport report = analyze("qd_small", "SELECT status FROM orders WHERE id = 5");
        assertEquals(AnalysisStatus.COMPLETED, report.status());
        assertEquals(List.of(), report.recommendations());
        assertEquals(1, report.metrics().plannerCalls()); // Nothing to test, so only the baseline.
    }

    @Test
    void aJoinGetsAnIndexOnTheInnerSide() {
        AnalysisReport report = analyze("qd_small", """
                SELECT i.quantity FROM orders o JOIN order_items i ON i.order_id = o.id WHERE o.id = 77""");
        assertEquals(AnalysisStatus.COMPLETED, report.status());
        assertEquals(List.of("CREATE INDEX ON order_items (order_id)"), ddl(report));
    }

    @Test
    void eachSchemaGetsItsOwnTable() {
        ConnectionProfile reader = TestDatabase.reader("qd_schemas");
        ConnectionProfile app = new ConnectionProfile(
                "app", reader.host(), reader.port(), reader.database(), reader.user(), reader.password(), "app");

        AnalysisReport own = analyze(app, request("SELECT b FROM t WHERE a = 5", Optional.empty()));
        assertEquals(List.of("CREATE INDEX ON app.t (a)"), ddl(own));
        assertEquals(Confidence.LOW, own.recommendations().get(0).confidence()); // 40% new rows since ANALYZE
        assertTrue(own.recommendations().get(0).warnings().get(0).contains("changed since its last ANALYZE"));

        // The search path finds app.t first, so a trial on a bare "t" would test the wrong table.
        AnalysisReport other = analyze(app, request("SELECT b FROM public.t WHERE a = 5", Optional.empty()));
        assertEquals(List.of("CREATE INDEX ON t (a)"), ddl(other));
        assertEquals(Confidence.MEDIUM, other.recommendations().get(0).confidence());
    }

    @Test
    void theSameTableNameInTwoSchemasGetsIndexesOnBoth() {
        AnalysisReport report = analyze("qd_schemas",
                "SELECT x.b FROM t x JOIN app.t y ON y.a = x.a WHERE x.a = 5 AND y.b = 3");
        assertEquals(AnalysisStatus.COMPLETED, report.status());
        assertTrue(ddl(report).stream().anyMatch(d -> d.startsWith("CREATE INDEX ON t ")), ddl(report).toString());
    }

    @Test
    void anIndexOnAColumnNamedLikeATypeIsRecognized() {
        AnalysisReport report = analyze("qd_schemas", "SELECT id FROM events WHERE \"timestamp\" = 5");
        assertEquals(List.of(), ddl(report));
        assertEquals(List.of(Reason.ALREADY_COVERED), report.dropped().stream().map(d -> d.reason()).toList());
    }

    @Test
    void aTextSampleTakesTheTypeOfTheColumn() {
        AnalysisReport mood = analyze("qd_schemas", "SELECT id FROM events WHERE m = $1",
                new TypedParameter("text", "bad"));
        assertEquals(List.of("CREATE INDEX ON events (m)"), ddl(mood));
        AnalysisReport code = analyze("qd_schemas", "SELECT id FROM events WHERE code = $1",
                new TypedParameter("text", "c77"));
        assertEquals(List.of("CREATE INDEX ON events (code)"), ddl(code));
    }

    // ---- Partial ----

    @Test
    void withoutHypoPgTheIndexesAreUntested() {
        for (String database : List.of("qd_plain", "qd_no_rights")) {
            AnalysisReport report = analyze(database, database.equals("qd_plain")
                    ? RUNNING_QUERY : "SELECT a FROM t WHERE a = 5");
            assertEquals(AnalysisStatus.PARTIAL, report.status());
            assertEquals(Optional.empty(), report.problem());
            assertTrue(report.limitations().get(0).endsWith("so no index was tested."));
            assertFalse(report.recommendations().isEmpty());
            for (Recommendation recommendation : report.recommendations()) {
                assertEquals(EvidenceLevel.E1_HEURISTIC, recommendation.evidenceLevel());
                assertEquals(EvaluationStatus.UNAVAILABLE, recommendation.evaluation().orElseThrow().status());
                assertEquals(Optional.empty(), recommendation.evaluation().orElseThrow().candidateRootCost());
            }
        }
    }

    @Test
    void aFailedPlanKeepsTheStaticFindings() {
        AnalysisReport report = analyze("qd_small", "SELECT id FROM orders WHERE id = 'secret-value' LIMIT 1");
        assertEquals(AnalysisStatus.PARTIAL, report.status());
        assertEquals(List.of("LimitWithoutOrder"), rules(report));
        assertTrue(report.problem().orElseThrow().message().contains("cannot plan this statement"));
        assertFalse(report.toString().contains("secret-value"));
    }

    // ---- Saved plans ----

    @Test
    void aSavedPlanGivesMeasuredFindings() throws Exception {
        AnalysisReport report = analyze(TestDatabase.reader("qd_small"),
                request(RUNNING_QUERY, Optional.of(savedPlan("running-query-analyzed"))));
        assertEquals(AnalysisStatus.COMPLETED, report.status());
        assertEquals(EvidenceKind.MEASURED, report.baseline().orElseThrow().evidenceKind());
        assertEquals(BEST, ddl(report).get(0));
        assertEquals(5, report.metrics().plannerCalls());
    }

    @Test
    void anUnusableSavedPlanIsReplacedAndReported() throws Exception {
        for (String plan : List.of("not json", savedPlan("hash-join-1m"))) {
            AnalysisReport report = analyze(TestDatabase.reader("qd_small"),
                    request(RUNNING_QUERY, Optional.of(plan)));
            assertEquals(AnalysisStatus.PARTIAL, report.status());
            assertEquals(EvidenceKind.ESTIMATED, report.baseline().orElseThrow().evidenceKind());
            assertTrue(report.limitations().get(0).startsWith("The saved plan was not used"));
            assertEquals(BEST, ddl(report).get(0));
        }
    }

    // ---- Unsupported, failed, cancelled ----

    @Test
    void anUnknownTableIsUnsupported() {
        AnalysisReport report = analyze("qd_small", "SELECT id FROM nothing");
        assertEquals(AnalysisStatus.UNSUPPORTED, report.status());
        assertTrue(report.problem().orElseThrow().message().contains("does not exist"));
        assertEquals(0, report.metrics().plannerCalls());
    }

    @Test
    void aPassedDeadlineFailsTheRequest() {
        AnalysisOptions d = AnalysisOptions.DEFAULTS;
        AnalysisOptions tooShort = new AnalysisOptions(d.beamWidth(), d.maxKeyColumns(), d.plannerCallBudget(),
                d.noiseThreshold(), d.minRows(), d.sortLimitFactor(), Duration.ofNanos(1));
        AnalysisReport report = analyze(TestDatabase.reader("qd_small"),
                new AnalysisRequest("r", RUNNING_QUERY, List.of(), "test", 1, Optional.empty(), tooShort));
        assertEquals(AnalysisStatus.FAILED, report.status());
        assertEquals(List.of(), report.findings());
        assertEquals(AnalysisStatus.COMPLETED, analyze("qd_small", RUNNING_QUERY).status()); // The next one works.
    }

    @Test
    void aDeadlineThatPassesAfterTheLastDatabaseCallFailsTheRequest() {
        AnalysisOptions d = AnalysisOptions.DEFAULTS;
        AnalysisOptions options = new AnalysisOptions(d.beamWidth(), d.maxKeyColumns(), d.plannerCallBudget(),
                d.noiseThreshold(), d.minRows(), d.sortLimitFactor(), Duration.ofSeconds(5));
        AnalysisControl slow = new AnalysisControl(stage -> {
            if (stage == AnalysisStage.REPORT) {
                DeadlineTest.sleep(5_100);
            }
        });
        AnalysisReport report = new AnalysisCoordinator().analyze(
                new AnalysisRequest("r", RUNNING_QUERY, List.of(), "test", 1, Optional.empty(), options),
                TestDatabase.reader("qd_small"), slow);
        assertEquals(AnalysisStatus.FAILED, report.status());
        assertEquals(List.of(), report.recommendations());
    }

    @ParameterizedTest
    @EnumSource(AnalysisStage.class)
    void cancelWorksInEveryStage(AnalysisStage when) {
        List<AnalysisStage> seen = new ArrayList<>();
        AnalysisControl[] control = new AnalysisControl[1];
        control[0] = new AnalysisControl(stage -> {
            seen.add(stage);
            if (stage == when) {
                control[0].cancel();
            }
        });
        AnalysisReport report = new AnalysisCoordinator().analyze(
                request(RUNNING_QUERY, Optional.empty()), TestDatabase.reader("qd_small"), control[0]);

        assertEquals(AnalysisStatus.CANCELLED, report.status());
        assertEquals(List.of(), report.findings());
        assertEquals(List.of(), report.recommendations());
        assertEquals(Arrays.asList(AnalysisStage.values()).subList(0, when.ordinal() + 1), seen);
    }
}
