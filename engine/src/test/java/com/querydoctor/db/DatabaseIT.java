package com.querydoctor.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.candidate.BeamSearchGenerator;
import com.querydoctor.candidate.CandidatePruner;
import com.querydoctor.db.DatabaseException.Kind;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.index.CandidateSet;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.plan.PlanNode;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.query.SqlIdentifiers;
import com.querydoctor.model.query.TypedParameter;
import com.querydoctor.model.schema.ColumnMetadata;
import com.querydoctor.model.schema.IndexKey;
import com.querydoctor.model.schema.IndexMetadata;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.parse.CheckedStatement;
import com.querydoctor.parse.SqlFeatureExtractor;
import com.querydoctor.parse.UnsupportedSqlException;
import com.querydoctor.plan.PlanDiagnosisEngine;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Runs against a real PostgreSQL 18 with {@code mvn verify -Pintegration}. */
class DatabaseIT {

    private static final String RUNNING_QUERY = """
            SELECT id, total_amount, created_at FROM orders
            WHERE customer_id = 128 AND status = 'PAID'
              AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
            ORDER BY created_at DESC LIMIT 20""";

    @BeforeAll
    static void addUnusualObjects() throws Exception {
        TestDatabase.admin("qd_small",
                "CREATE TYPE mood AS ENUM ('ok', 'bad')",
                "CREATE TYPE pair AS (x int, y int)",
                "CREATE DOMAIN amount AS int CHECK (VALUE > 0)",
                "CREATE TABLE odd (a int, \"Odd Name\" varchar(10), j json, m mood, p pair, d amount, gone int, "
                        + "tags int[], names varchar[], docs json[])",
                "ALTER TABLE odd DROP COLUMN gone",
                "CREATE INDEX odd_special ON odd (\"Odd Name\" varchar_pattern_ops, a DESC NULLS LAST, "
                        + "(a + 1), \"Odd Name\" COLLATE \"C\" DESC) INCLUDE (d) WHERE a > 0",
                "CREATE INDEX odd_hash ON odd USING hash (a)",
                "CREATE VIEW a_view AS SELECT * FROM orders",
                "CREATE MATERIALIZED VIEW a_matview AS SELECT 1 AS id",
                "CREATE TABLE a_partitioned (id int) PARTITION BY RANGE (id)",
                "CREATE TABLE secret (id int)",
                "CREATE SCHEMA other",
                "CREATE TABLE other.orders (id int, only_here int)",
                "GRANT USAGE ON SCHEMA other TO qd_reader",
                "GRANT SELECT ON odd, a_view, a_matview, a_partitioned, other.orders TO qd_reader");
    }

    // ---- Sessions ----

    @Test
    void aSessionKnowsItsServer() throws Exception {
        try (DatabaseSession one = TestDatabase.open("qd_small");
                DatabaseSession two = TestDatabase.open("qd_small");
                DatabaseSession plain = TestDatabase.open("qd_plain")) {
            assertTrue(one.serverVersion().startsWith("18."), one.serverVersion());
            assertEquals(Optional.of(new DatabaseSession.HypoPg("1.4.6", "public")), one.hypoPg());
            assertEquals(Optional.empty(), plain.hypoPg());
            assertEquals(one.backendPid(), one.currentBackend());
            assertNotEquals(one.backendPid(), two.backendPid());
        }
    }

    @Test
    void closingASessionEndsItsServerProcess() throws Exception {
        DatabaseSession closed = TestDatabase.open("qd_small");
        closed.close();
        closed.close();
        try (DatabaseSession session = TestDatabase.open("qd_small")) {
            long alive = 1;
            for (int i = 0; i < 50 && alive > 0; i++) {
                Thread.sleep(50);
                alive = session.query("SELECT count(*) FROM pg_stat_activity WHERE pid = ?",
                        row -> row.getLong(1), closed.backendPid()).get(0);
            }
            assertEquals(0, alive);
        }
    }

    @Test
    void aSessionCannotWriteEvenWithTheRights() throws Exception {
        TestDatabase.admin("qd_plain", "GRANT ALL ON orders TO qd_reader", "GRANT CREATE ON SCHEMA public TO qd_reader");
        for (String sql : List.of("DELETE FROM orders RETURNING 1", "CREATE INDEX ON orders (status)")) {
            try (DatabaseSession session = TestDatabase.open("qd_plain")) {
                DatabaseException e = assertThrows(DatabaseException.class,
                        () -> session.query(sql, row -> null));
                assertTrue(e.getMessage().contains("25006"), e.getMessage()); // read-only transaction
            }
        }
    }

    @Test
    void theTimeLimitCoversTheWholeSession() throws Exception {
        long start = System.nanoTime();
        try (DatabaseSession session = new SessionManager().open(
                TestDatabase.reader("qd_small"), Duration.ofSeconds(2))) {
            session.query("SELECT pg_sleep(1)", row -> null);
            DatabaseException slow = assertThrows(DatabaseException.class,
                    () -> session.query("SELECT pg_sleep(60)", row -> null));
            assertEquals(Kind.TIMEOUT, slow.kind());
            DatabaseException late = assertThrows(DatabaseException.class, session::currentBackend);
            assertEquals(Kind.TIMEOUT, late.kind());
        }
        assertTrue(System.nanoTime() - start < 5_000_000_000L);
    }

    @Test
    void cancelStopsARunningStatement() throws Exception {
        long start = System.nanoTime();
        try (DatabaseSession session = TestDatabase.open("qd_small")) {
            CompletableFuture<DatabaseException> running = CompletableFuture.supplyAsync(() ->
                    assertThrows(DatabaseException.class, () -> session.query("SELECT pg_sleep(20)", row -> null)));
            Thread.sleep(500);
            session.cancel();
            assertEquals(Kind.CANCELLED, running.get().kind());
            assertEquals(Kind.CANCELLED,
                    assertThrows(DatabaseException.class, session::currentBackend).kind());
        }
        assertTrue(System.nanoTime() - start < 10_000_000_000L);
    }

    @Test
    void connectionProblemsAreClearAndLeakNothing() {
        ConnectionProfile good = TestDatabase.reader("qd_small");
        Map<ConnectionProfile, Kind> cases = Map.of(
                TestDatabase.profile(good.host(), good.port(), "qd_small", "wrong-secret"), Kind.LOGIN,
                TestDatabase.profile(good.host(), good.port(), "missing", good.password()), Kind.CONNECTION,
                TestDatabase.profile("localhost", 1, "qd_small", "wrong-secret"), Kind.CONNECTION);
        assertEquals("The database asks for a password.", assertThrows(DatabaseException.class,
                () -> new SessionManager().open(TestDatabase.profile(good.host(), good.port(), "qd_small", ""),
                        Duration.ofSeconds(10))).getMessage());
        cases.forEach((profile, kind) -> {
            DatabaseException e = assertThrows(DatabaseException.class,
                    () -> new SessionManager().open(profile, Duration.ofSeconds(10)));
            assertEquals(kind, e.kind());
            assertFalse((e + " " + profile).contains(profile.password()));
            assertNull(e.getCause());
        });
    }

    // ---- Catalog ----

    private static QueryFeatures features(String sql) throws UnsupportedSqlException {
        return new SqlFeatureExtractor().extract(sql, List.of()).features();
    }

    private static SchemaMetadata catalog(String sql) throws Exception {
        try (DatabaseSession session = TestDatabase.open("qd_small")) {
            return new CatalogReader().read(session, features(sql));
        }
    }

    @Test
    void readsTablesColumnsAndIndexes() throws Exception {
        SchemaMetadata metadata = catalog("SELECT o.id FROM orders o JOIN customers c ON c.id = o.customer_id");

        assertEquals(List.of("orders", "customers"), metadata.tables().stream().map(t -> t.name()).toList());
        assertEquals(Optional.of(100_000L), metadata.tables().get(0).estimatedRows());
        assertEquals(List.of("id", "customer_id", "region", "status", "total_amount", "created_at"),
                metadata.tables().get(0).columns().stream().map(ColumnMetadata::name).toList());
        IndexMetadata primaryKey = metadata.indexes().get(0);
        assertEquals("orders_pkey", primaryKey.name());
        assertEquals(List.of(IndexKey.column("id", false)), primaryKey.keys());
        assertTrue(primaryKey.valid());
    }

    @Test
    void readsUnusualColumnsAndIndexes() throws Exception {
        SchemaMetadata metadata = catalog("SELECT a FROM odd");
        Map<String, Boolean> btree = metadata.tables().get(0).columns().stream()
                .collect(Collectors.toMap(ColumnMetadata::name, ColumnMetadata::btreeKey));
        Map<String, IndexMetadata> indexes = metadata.indexes().stream()
                .collect(Collectors.toMap(IndexMetadata::name, Function.identity()));

        assertEquals(Optional.empty(), metadata.tables().get(0).estimatedRows()); // never analyzed
        assertEquals(Map.of("a", true, "Odd Name", true, "j", false, "m", true, "p", false, "d", true,
                "tags", true, "names", true, "docs", false), btree);
        assertEquals(new IndexMetadata("odd_special", metadata.tables().get(0).oid(), "btree", List.of(
                        new IndexKey("\"Odd Name\"", "pg_catalog.varchar_pattern_ops", false, false),
                        new IndexKey("a", "", true, false),
                        new IndexKey("((a + 1))", "", false, false),
                        new IndexKey("\"Odd Name\"", "COLLATE pg_catalog.\"C\"", true, true)),
                List.of("d"), Optional.of("(a > 0)"), true), indexes.get("odd_special"));
        assertEquals("hash", indexes.get("odd_hash").accessMethod());
    }

    /** An index is found by comparing names, so both sides must quote the same words. */
    @Test
    void namesAreQuotedLikePostgreSql() throws Exception {
        try (DatabaseSession session = TestDatabase.open("qd_small")) {
            Map<String, String> expected = new TreeMap<>();
            session.query("SELECT word, quote_ident(word) FROM pg_get_keywords()",
                    row -> expected.put(row.getString(1), row.getString(2)));
            Map<String, String> ours = new TreeMap<>();
            expected.keySet().forEach(word -> ours.put(word, SqlIdentifiers.quote(word)));
            assertTrue(expected.size() > 400);
            assertEquals(expected, ours);
        }
    }

    @Test
    void theSameNameInTwoSchemasIsTwoTables() throws Exception {
        QueryFeatures features = features("SELECT a.id FROM orders a JOIN other.orders b ON b.id = a.id");
        SchemaMetadata metadata = catalog("SELECT a.id FROM orders a JOIN other.orders b ON b.id = a.id");
        assertEquals(List.of("public", "other"), features.tables().stream()
                .map(table -> metadata.find(table).orElseThrow().schema()).toList());
    }

    @Test
    void aSchemaNameSelectsTheTable() throws Exception {
        assertEquals("other", catalog("SELECT only_here FROM other.orders").tables().get(0).schema());
        assertEquals("public", catalog("SELECT id FROM orders").tables().get(0).schema());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "SELECT id FROM nothing                       | does not exist",
            "SELECT id FROM nowhere.orders                | does not exist",
            "SELECT nope FROM orders                      | column nope does not exist",
            "SELECT id FROM orders WHERE nope = 1         | column nope does not exist",
            "SELECT id FROM orders ORDER BY nope          | column nope does not exist",
            "SELECT ctid FROM orders                      | column ctid does not exist",
            "SELECT id FROM a_view                        | a view",
            "SELECT id FROM a_matview                     | a view",
            "SELECT id FROM a_partitioned                 | a partitioned table",
            "SELECT rolname FROM pg_authid                | system table",
            "SELECT relname FROM pg_catalog.pg_class      | system table",
            "SELECT a FROM odd WHERE p = '(1,2)'          | user-defined type"})
    void objectsOutsideTheScopeAreRejected(String sql, String reason) {
        UnsupportedSqlException e = assertThrows(UnsupportedSqlException.class, () -> catalog(sql));
        assertTrue(e.getMessage().contains(reason), e.getMessage());
    }

    // ---- Plans ----

    @Test
    void theRunningQueryGoesFromTextToShortlist() throws Exception {
        CheckedStatement statement = new SqlFeatureExtractor().extract(RUNNING_QUERY, List.of());
        QueryFeatures features = statement.features();
        AnalysisOptions options = AnalysisOptions.DEFAULTS;
        try (DatabaseSession session = TestDatabase.open("qd_small")) {
            SchemaMetadata metadata = new CatalogReader().read(session, features);
            ExecutionPlan plan = new PlanReader().read(session, statement.plannableSql());
            List<PlanFinding> findings = new PlanDiagnosisEngine().diagnose(plan, features, metadata, options);
            CandidateSet pool = new BeamSearchGenerator(options).generate(features, findings, metadata);
            CandidateSet shortlist = new CandidatePruner(options).shortlist(pool, features, metadata);

            assertEquals(List.of("Limit", "Sort", "Seq Scan"), plan.nodes().map(PlanNode::nodeType).toList());
            assertEquals(List.of("SortUnderLimit", "SeqScanSelectiveFilter"),
                    findings.stream().map(PlanFinding::ruleId).toList());
            assertEquals(List.of("CREATE INDEX ON orders (customer_id, status, created_at DESC)",
                    "CREATE INDEX ON orders (customer_id, created_at DESC)",
                    "CREATE INDEX ON orders (status, created_at DESC)"),
                    shortlist.kept().stream().map(c -> c.toDdl()).toList());
        }
    }

    @Test
    void sampleValuesGiveTheSamePlanAsConstants() throws Exception {
        List<TypedParameter> samples = List.of(new TypedParameter("text", "PAID"),
                new TypedParameter("bigint", "128"), new TypedParameter("timestamptz", "2026-01-01 00:00:00+00"));
        String constants = new SqlFeatureExtractor().extract(RUNNING_QUERY, List.of()).plannableSql();
        String placeholders = new SqlFeatureExtractor().extract(RUNNING_QUERY
                .replace("128", "$2").replace("'PAID'", "$1")
                .replace("TIMESTAMPTZ '2026-01-01 00:00:00+00'", "$3"), samples).plannableSql();
        try (DatabaseSession session = TestDatabase.open("qd_small")) {
            assertEquals(new PlanReader().read(session, constants),
                    new PlanReader().read(session, placeholders));
        }
    }

    @Test
    void textInTheSqlIsNeverTakenForSyntax() throws Exception {
        String sql = "SELECT id FROM orders WHERE status = 'a?b {fn x} $1 ;' AND region = $1";
        String plannable = new SqlFeatureExtractor()
                .extract(sql, List.of(new TypedParameter("text", "x'; DROP TABLE orders; --"))).plannableSql();
        try (DatabaseSession session = TestDatabase.open("qd_small")) {
            assertTrue(new PlanReader().read(session, plannable).root().totalCost() > 0);
        }
    }

    @Test
    void planningErrorsAreClearAndLeakNothing() throws Exception {
        try (DatabaseSession session = TestDatabase.open("qd_small")) {
            DatabaseException e = assertThrows(DatabaseException.class,
                    () -> new PlanReader().read(session, "SELECT id FROM orders WHERE id = 'secret-value'"));
            assertEquals(Kind.OTHER, e.kind());
            assertFalse(e.getMessage().contains("secret-value"));
        }
        try (DatabaseSession session = TestDatabase.open("qd_small")) {
            assertEquals(Kind.PERMISSION, assertThrows(DatabaseException.class,
                    () -> new PlanReader().read(session, "SELECT id FROM secret")).kind());
        }
    }
}
