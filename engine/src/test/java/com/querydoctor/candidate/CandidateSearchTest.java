package com.querydoctor.candidate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.candidate.TableKeys.Key;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.CandidateSet;
import com.querydoctor.model.index.DroppedCandidate;
import com.querydoctor.model.index.DroppedCandidate.Reason;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.plan.FindingSeverity;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.schema.ColumnMetadata;
import com.querydoctor.model.schema.IndexKey;
import com.querydoctor.model.schema.IndexMetadata;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.model.schema.TableMetadata;
import com.querydoctor.parse.SqlFeatureExtractor;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CandidateSearchTest {

    private static final String RUNNING_QUERY = """
            SELECT id, total_amount, created_at FROM orders
            WHERE customer_id = 128 AND status = 'PAID'
              AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
            ORDER BY created_at DESC LIMIT 20""";

    private static final TableMetadata ORDERS =
            table(1, "orders", "id", "customer_id", "region", "status", "total_amount", "created_at", "doc:json");
    private static final TableMetadata ITEMS = table(2, "order_items", "id", "order_id", "product_id", "quantity");
    private static final TableMetadata T = table(3, "t", "a", "b", "c", "d", "e", "f", "g", "h");

    private static TableMetadata table(long oid, String name, String... columns) {
        return new TableMetadata(oid, "public", name, Optional.of(100_000L), false, Arrays.stream(columns)
                .map(c -> new ColumnMetadata(c.replace(":json", ""), "x", !c.endsWith(":json"))).toList());
    }

    /** An existing index, written as {@code customer_id, created_at DESC}. */
    private static IndexMetadata index(TableMetadata table, String keys) {
        return new IndexMetadata("existing", table.oid(), "btree", Arrays.stream(keys.split(", "))
                .map(k -> IndexKey.column(k.replace(" DESC", ""), k.endsWith(" DESC"))).toList(),
                List.of(), Optional.empty(), true);
    }

    private static AnalysisOptions options(int beam, int length, int budget) {
        return new AnalysisOptions(beam, length, budget, 0.02, 1_000, 10, Duration.ofSeconds(30));
    }

    private static QueryFeatures features(String sql) throws Exception {
        return new SqlFeatureExtractor().extract(sql, List.of()).features();
    }

    private static CandidateSet search(String sql, AnalysisOptions options, IndexMetadata... existing)
            throws Exception {
        QueryFeatures features = features(sql);
        SchemaMetadata metadata = new SchemaMetadata(List.of(ORDERS, ITEMS, T), List.of(existing));
        CandidateSet pool = new BeamSearchGenerator(options).generate(features, List.of(), metadata);
        return new CandidatePruner(options).shortlist(pool, features, metadata);
    }

    private static List<String> keys(Stream<IndexCandidate> candidates) {
        return candidates.map(c -> c.toDdl().replace("CREATE INDEX ON ", "")).toList();
    }

    private static List<String> shortlist(String sql, IndexMetadata... existing) throws Exception {
        return keys(search(sql, AnalysisOptions.DEFAULTS, existing).kept().stream());
    }

    private static List<String> dropped(CandidateSet set, Reason reason) {
        return keys(set.dropped().stream().filter(d -> d.reason() == reason).map(DroppedCandidate::candidate));
    }

    // ---- The running query ----

    @Test
    void runningQueryGivesTheShortlistOfListing32() throws Exception {
        CandidateSet result = search(RUNNING_QUERY, AnalysisOptions.DEFAULTS);

        assertEquals(List.of("orders (customer_id, status, created_at DESC)",
                "orders (customer_id, created_at DESC)",
                "orders (status, created_at DESC)"), keys(result.kept().stream()));
        assertTrue(dropped(result, Reason.BUDGET)
                .containsAll(List.of("orders (customer_id)", "orders (status)", "orders (created_at DESC)")));
        assertTrue(dropped(result, Reason.DUPLICATE).containsAll(List.of(
                "orders (customer_id, status, created_at)", "orders (status, customer_id)")));
    }

    @Test
    void onlyCandidatesCutByTheBudgetAreMarkedAsSkipped() throws Exception {
        CandidateSet result = search(RUNNING_QUERY, AnalysisOptions.DEFAULTS);

        assertFalse(dropped(result, Reason.BUDGET).isEmpty());
        for (DroppedCandidate drop : result.dropped()) {
            assertEquals(drop.reason() == Reason.BUDGET ? Optional.of(EvaluationStatus.SKIPPED_BUDGET) : Optional.empty(),
                    drop.evaluation().map(CandidateEvaluation::status), drop.toString());
        }
    }

    @Test
    void everyDroppedCandidateHasAReasonAndNothingIsBothKeptAndDropped() throws Exception {
        CandidateSet result = search(RUNNING_QUERY, AnalysisOptions.DEFAULTS, index(ORDERS, "customer_id"));
        List<String> kept = result.kept().stream().map(IndexCandidate::signature).toList();

        for (DroppedCandidate drop : result.dropped()) {
            assertFalse(drop.detail().isBlank());
            assertFalse(kept.contains(drop.candidate().signature()), drop.toString());
        }
        assertEquals(kept.size(), kept.stream().distinct().count());
    }

    @Test
    void theRationaleNamesTheClausesAndFindings() throws Exception {
        QueryFeatures features = features(RUNNING_QUERY);
        PlanFinding sort = new PlanFinding("SortUnderLimit", Optional.empty(), "", FindingSeverity.WARNING,
                List.of(features.sortKeys().get(0).source()));
        IndexCandidate best = new BeamSearchGenerator(AnalysisOptions.DEFAULTS).generate(features, List.of(sort),
                new SchemaMetadata(List.of(ORDERS), List.of())).kept().get(0);

        assertEquals("customer_id is compared with =; status is compared with =; created_at has a range "
                + "condition and gives the ORDER BY order. Related findings: SortUnderLimit.", best.rationale());
    }

    @ParameterizedTest
    @CsvSource({"2, 3, 3", "4, 3, 3", "8, 3, 5", "8, 3, 10", "1, 1, 1", "4, 3, 0"})
    void limitsHoldAndTheRequiredPatternSurvives(int beam, int length, int budget) throws Exception {
        List<String> kept = keys(search(RUNNING_QUERY, options(beam, length, budget)).kept().stream());

        assertTrue(kept.size() <= budget);
        assertEquals(budget > 0, kept.contains("orders (customer_id, status, created_at DESC)"));
    }

    // ---- Several tables ----

    private static List<String> turns(String sql, int budget, Optional<Long> rowsOfT) throws Exception {
        SchemaMetadata metadata = new SchemaMetadata(List.of(sized(ORDERS, Optional.of(1_000_000L)),
                sized(ITEMS, Optional.of(25L)), sized(T, rowsOfT)), List.of());
        CandidateSet pool = new BeamSearchGenerator(options(4, 3, budget)).generate(features(sql), List.of(), metadata);
        return keys(new CandidatePruner(options(4, 3, budget)).shortlist(pool, features(sql), metadata).kept().stream());
    }

    private static TableMetadata sized(TableMetadata table, Optional<Long> rows) {
        return new TableMetadata(table.oid(), table.schema(), table.name(), rows, false, table.columns());
    }

    /** The equality on the tiny table is a required pattern, the join column of the large one is not. */
    @Test
    void theLargestTableIsTestedFirstAndEveryTableGetsATurn() throws Exception {
        String sql = "SELECT i.id FROM order_items i, orders o, t WHERE i.quantity = 5 AND i.order_id = o.region "
                + "AND o.customer_id = t.a AND t.b = 1";
        List<String> kept = turns(sql, 4, Optional.of(1_000L));
        assertTrue(kept.get(0).startsWith("orders ("), kept.toString());
        assertEquals("t (b)", kept.get(1));
        assertEquals("order_items (quantity)", kept.get(2));
        assertTrue(kept.get(3).startsWith("orders ("), kept.toString());
        assertEquals(kept.subList(0, 1), turns(sql, 1, Optional.of(1_000L)));
    }

    @Test
    void aTableOfUnknownSizeIsNotPutLast() throws Exception {
        String sql = "SELECT o.id FROM orders o JOIN t ON t.a = o.customer_id WHERE t.b = 1";
        assertEquals(List.of("t (b)"), turns(sql, 1, Optional.empty()));
        assertEquals(List.of("orders (customer_id)"), turns(sql, 1, Optional.of(1_000L)));
    }

    // ---- Canonical forms (Section 2.10.3, Figure 2.10) ----

    private static List<Key> canonical(String sql, String keys) throws Exception {
        List<Key> parsed = new ArrayList<>();
        for (String key : keys.split(", ")) {
            parsed.add(new Key(key.replace(" DESC", ""), key.endsWith(" DESC")));
        }
        SchemaMetadata metadata = new SchemaMetadata(List.of(ORDERS, ITEMS, T), List.of());
        return TableKeys.of(features(sql), metadata).get(0).canonical(parsed);
    }

    @Test
    void theFiveKeysOfFigure210FormTwoClasses() throws Exception {
        Map<String, Long> classes = Stream.of("customer_id, status, created_at DESC",
                        "status, customer_id, created_at DESC", "customer_id, status, created_at",
                        "status, customer_id, created_at", "customer_id, created_at DESC, status")
                .map(keys -> {
                    try {
                        return TableKeys.describe(canonical(RUNNING_QUERY, keys));
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }).collect(Collectors.groupingBy(k -> k, Collectors.counting()));

        assertEquals(Map.of("(customer_id, status, created_at DESC)", 4L,
                "(customer_id, created_at DESC, status)", 1L), classes);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "a DESC, b          | (a DESC, b)",
            "a, b DESC          | (a DESC, b)",
            "a DESC, b DESC     | (a DESC)",
            "b, a DESC          | ()",
            "a DESC, c          | (a DESC)",
            "a, b DESC, c, d    | (a DESC, b)"})
    void aMixedOrderCanBeReversedOnlyAsAWhole(String keys, String expected) throws Exception {
        assertEquals(expected, TableKeys.describe(canonical("SELECT a FROM t ORDER BY a DESC, b", keys)));
    }

    @Test
    void aWrongDirectionStaysWrongWhenTheColumnIsAlsoFiltered() throws Exception {
        String sql = "SELECT a FROM t WHERE b > 5 ORDER BY a DESC, b LIMIT 10";

        assertEquals("(a DESC, b DESC)", TableKeys.describe(canonical(sql, "a DESC, b DESC")));
        assertEquals("(a DESC, b DESC)", TableKeys.describe(canonical(sql, "a, b")));
        assertEquals("(a DESC, b)", TableKeys.describe(canonical(sql, "a, b DESC")));
        // So this existing index must not hide the index that really gives the order.
        assertTrue(shortlist(sql, index(T, "a DESC, b DESC")).contains("t (a DESC, b)"));
        assertFalse(shortlist(sql, index(T, "a, b DESC")).contains("t (a DESC, b)"));
    }

    // ---- Existing indexes ----

    @Test
    void anEquivalentExistingIndexCoversTheCandidate() throws Exception {
        for (String keys : List.of("customer_id, status, created_at DESC", "status, customer_id, created_at",
                "customer_id DESC, status, created_at DESC", "customer_id, status, created_at DESC, region")) {
            CandidateSet result = search(RUNNING_QUERY, AnalysisOptions.DEFAULTS, index(ORDERS, keys));
            assertEquals(List.of("orders (customer_id, status, created_at DESC)"),
                    dropped(result, Reason.ALREADY_COVERED), keys);
        }
    }

    @Test
    void aSharedPrefixOrAnUnusableIndexCoversNothing() throws Exception {
        IndexKey customer = IndexKey.column("customer_id", false);
        for (IndexMetadata existing : List.of(
                index(ORDERS, "customer_id, region, status, created_at"),
                index(ITEMS, "id"),
                new IndexMetadata("invalid", 1, "btree", List.of(customer), List.of(), Optional.empty(), false),
                new IndexMetadata("partial", 1, "btree", List.of(customer), List.of(), Optional.of("x"), true),
                new IndexMetadata("hash", 1, "hash", List.of(customer), List.of(), Optional.empty(), true),
                new IndexMetadata("ops", 1, "btree", List.of(new IndexKey("customer_id", "my_ops", false, false)),
                        List.of(), Optional.empty(), true),
                new IndexMetadata("nulls", 1, "btree", List.of(new IndexKey("customer_id", "", false, true)),
                        List.of(), Optional.empty(), true),
                new IndexMetadata("expression", 1, "btree", List.of(new IndexKey("lower(status)", "", false, false)),
                        List.of(), Optional.empty(), true))) {
            assertEquals(List.of(), dropped(search(RUNNING_QUERY, AnalysisOptions.DEFAULTS, existing),
                    Reason.ALREADY_COVERED), existing.name());
        }
    }

    @Test
    void aPrimaryKeyLookupNeedsNoIndex() throws Exception {
        assertEquals(List.of(), shortlist("SELECT status FROM orders WHERE id = 5", index(ORDERS, "id")));
    }

    // ---- Other shapes of queries ----

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "SELECT a FROM t                                             | ",
            "SELECT a FROM t WHERE a <> 1                                | ",
            "SELECT a FROM t WHERE a = 1                                 | t (a)",
            "SELECT a FROM t WHERE a = 1 AND a > 0                       | t (a)",
            "SELECT a FROM t ORDER BY a LIMIT 20                         | t (a)",
            "SELECT a FROM t ORDER BY a DESC, b LIMIT 20                 | t (a DESC, b)",
            "SELECT a FROM t WHERE a = 1 ORDER BY a, b DESC LIMIT 5      | t (a, b DESC)",
            "SELECT a FROM t WHERE a = 1 ORDER BY b DESC NULLS LAST      | t (a)",
            "SELECT a FROM t WHERE c = 1 AND b = 2 AND a = 3 ORDER BY d  | t (c, b, a, d)"})
    void theFirstSuggestion(String sql, String expected) throws Exception {
        List<String> shortlist = shortlist(sql);
        assertEquals(Optional.ofNullable(expected), shortlist.stream().findFirst());
    }

    @Test
    void aJoinGetsCandidatesOnBothTables() throws Exception {
        List<String> shortlist = shortlist("SELECT o.id, i.quantity FROM orders o "
                + "JOIN order_items i ON i.order_id = o.id WHERE o.customer_id = 128",
                index(ORDERS, "id"), index(ITEMS, "id"));

        assertEquals("orders (customer_id)", shortlist.get(0));
        assertTrue(shortlist.contains("order_items (order_id)"), shortlist.toString());
    }

    @Test
    void anOrderFromTwoTablesCannotComeFromOneIndex() throws Exception {
        List<String> shortlist = shortlist("SELECT o.id FROM orders o JOIN order_items i ON i.order_id = o.id "
                + "ORDER BY o.region, i.quantity");

        assertTrue(shortlist.stream().noneMatch(k -> k.contains("region") || k.contains("quantity")));
    }

    @Test
    void aSelfJoinKeepsVariantsApart() throws Exception {
        CandidateSet result = search("SELECT x.a FROM t x JOIN t y ON x.a = y.b WHERE x.c = 1 AND x.d = 2 AND y.d = 3",
                options(8, 3, 20));

        assertEquals(List.of(), dropped(result, Reason.DUPLICATE));
        assertTrue(keys(result.kept().stream()).containsAll(List.of("t (c, d)", "t (d, c)")));
    }

    @Test
    void theReasonNamesTheUseInEveryAliasOfTheTable() throws Exception {
        // Seen from x alone, column b would have no use: it comes after an ORDER BY column that is no key.
        CandidateSet result = search("SELECT x.c FROM t x JOIN t y ON x.c = y.c WHERE y.b = 1 ORDER BY x.a, x.b",
                options(8, 2, 50));

        Map<String, String> reasons = result.kept().stream()
                .collect(Collectors.toMap(IndexCandidate::keyList, IndexCandidate::rationale));
        assertEquals("b is compared with =.", reasons.get("(b)"));
        Stream.concat(result.kept().stream(), result.dropped().stream().map(DroppedCandidate::candidate))
                .forEach(c -> assertFalse(c.rationale().matches(".*\\w [;.].*"), c.rationale()));
    }

    @Test
    void anUnsupportedColumnIsReportedAndLeftOut() throws Exception {
        CandidateSet result = search("SELECT id FROM orders WHERE customer_id = 1 AND doc = '{}' AND nope = 2",
                AnalysisOptions.DEFAULTS);

        assertEquals(List.of("orders (customer_id)"), keys(result.kept().stream()));
        assertEquals(List.of("orders (doc)", "orders (nope)"), dropped(result, Reason.UNSUPPORTED_COLUMN));
    }

    @Test
    void aWideQueryStaysWithinTheSearchLimits() throws Exception {
        CandidateSet result = search("SELECT a FROM t WHERE a = 1 AND b = 2 AND c = 3 AND d > 4 AND e > 5 "
                + "AND f > 6 ORDER BY g DESC, h LIMIT 10", AnalysisOptions.DEFAULTS);

        assertEquals(3, result.kept().size());
        assertEquals("t (a, b, c, g DESC, h)", keys(result.kept().stream()).get(0));
        assertFalse(dropped(result, Reason.SEARCH_LIMIT).isEmpty());
        // At most β states per depth join the required patterns: one with the order, three with a range.
        assertTrue(result.kept().size() + dropped(result, Reason.BUDGET).size() <= 4 + 3 * 4);
    }

    /** Equation 3.1 by hand: 0.35 equality + 0.25 order + 0.20 range + 0.10 join - 0.10 cost. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "a          | 3 | c, a | 0.175",
            "a          | 1 | c, a | 0.175",
            "a, b       | 3 | c, a | 0.325",
            "a, b       | 3 | a, c | 0.300",
            "a, b, c    | 3 | c, a | 0.500",
            "a, b, d    | 3 | c, a | 0.425",
            "a, b, d, e | 3 | c, a | 0.550",
            "c          | 3 | e    | 0.200",
            "d, e       | 3 | c, a | 0.225"})
    void theScoreFollowsEquation31(String keys, int width, String existing, double expected) throws Exception {
        assertScore(expected, "SELECT a FROM t WHERE a = 1 AND b = 2 AND c > 3 ORDER BY d, e", keys, width,
                index(T, existing));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "c, a | 0.375", "c, a, b | 0.400", "c, a, d | 0.550", "a, c | 0.025"})
    void joinColumnsCountInTheScore(String keys, double expected) throws Exception {
        assertScore(expected, "SELECT x.a FROM t x JOIN orders o ON x.a = o.id JOIN order_items i ON x.b = i.id "
                + "WHERE x.c = 1 AND x.d > 2", keys, 3, index(ORDERS, "c, a"));
    }

    private static void assertScore(double expected, String sql, String keys, int width, IndexMetadata existing)
            throws Exception {
        List<Key> parsed = Arrays.stream(keys.split(", ")).map(key -> new Key(key, false)).toList();
        SchemaMetadata metadata = new SchemaMetadata(List.of(ORDERS, ITEMS, T), List.of(existing));
        assertEquals(expected, KeyScore.of(TableKeys.of(features(sql), metadata).get(0), parsed, width, metadata.indexes()),
                1e-9);
    }

    // ---- What the limits keep ----

    @Test
    void afterTheRequiredKeysEachLeadingColumnGetsATurn() throws Exception {
        CandidateSet result = search("SELECT a FROM t WHERE a = 1 AND b = 2 AND c > 3", options(4, 3, 4));
        // (a, b) scores higher than (c), but its leading column had its turn.
        assertEquals(List.of("t (a, b, c)", "t (a, c)", "t (b, c)", "t (c)"), keys(result.kept().stream()));
    }

    @Test
    void theBeamKeepsTheBestWithAtMostHalfOfOneLeadingColumn() throws Exception {
        CandidateSet result = search("SELECT a FROM t WHERE a = 1 AND b > 2 AND c > 3 AND d > 4", options(3, 2, 50));
        assertEquals(List.of("t (d)", "t (b, d)", "t (c, b)", "t (c, d)"), dropped(result, Reason.SEARCH_LIMIT));
        // The order scores higher than the range, although the range comes first in the SQL.
        assertEquals(List.of("t (a)"), dropped(search("SELECT a FROM t WHERE a > 1 ORDER BY b", options(1, 1, 50)),
                Reason.SEARCH_LIMIT));
    }

    // ---- Several tables ----

    @Test
    void aliasesOfDifferentTablesAreJudgedAlone() throws Exception {
        List<String> shortlist = keys(search("SELECT o.id FROM orders o JOIN order_items i ON i.order_id = o.id "
                + "WHERE o.customer_id = 1 AND o.status = 'x' AND i.id = 5", options(8, 3, 50)).kept().stream());

        assertTrue(shortlist.contains("orders (customer_id, status)"), shortlist.toString());
        assertFalse(shortlist.contains("orders (status, customer_id)"), shortlist.toString());
        assertTrue(shortlist.contains("orders (id)"), shortlist.toString());
    }

    @Test
    void theReasonSpeaksOnlyOfItsOwnTable() throws Exception {
        QueryFeatures features = features("SELECT o.id FROM orders o JOIN order_items i ON i.order_id = o.id "
                + "WHERE i.id = 5");
        PlanFinding onItems = new PlanFinding("SeqScanSelectiveFilter", Optional.empty(), "", FindingSeverity.WARNING,
                features.predicates().stream().filter(p -> p.joinColumn().isEmpty()).map(p -> p.source()).toList());
        Map<String, String> reasons = new BeamSearchGenerator(AnalysisOptions.DEFAULTS).generate(features,
                List.of(onItems), new SchemaMetadata(List.of(ORDERS, ITEMS), List.of())).kept().stream()
                .collect(Collectors.toMap(IndexCandidate::toDdl, IndexCandidate::rationale));

        assertEquals("id joins another table.", reasons.get("CREATE INDEX ON orders (id)"));
        assertEquals("id is compared with =. Related findings: SeqScanSelectiveFilter.",
                reasons.get("CREATE INDEX ON order_items (id)"));
    }

    @Test
    void anOrderWithAnUnsupportedColumnCannotComeFromAnIndex() throws Exception {
        assertEquals(List.of(), shortlist("SELECT id FROM orders ORDER BY region, doc LIMIT 5"));
    }
}
