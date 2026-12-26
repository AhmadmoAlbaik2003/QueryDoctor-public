package com.querydoctor.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.model.schema.TableMetadata;
import com.querydoctor.parse.SqlFeatureExtractor;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Every rule just below, exactly at and just above its limits. {@link PlanDiagnosisTest} uses real plans. */
class PlanRulesTest {

    private static final String SCAN = "SeqScanSelectiveFilter";
    private static final String SORT = "SortUnderLimit";
    private static final String LOOP = "NestedLoopManyLookups";
    private static final String GAP = "RowEstimateGap";
    private static final String BITMAP = "BitmapHeapScan";

    private static final String FILTER = "SELECT id FROM orders WHERE status = 'PAID'";
    private static final String JOIN = "SELECT o.id FROM orders o JOIN items i ON i.order_id = o.id";

    /** One step; {@code extra} holds more fields, each with a comma in front. */
    private static String step(String type, Object rows, String extra, String... children) {
        return "{\"Node Type\": \"" + type + "\", \"Startup Cost\": 0, \"Total Cost\": 1, \"Plan Rows\": " + rows
                + extra + (children.length == 0 ? "" : ", \"Plans\": [" + String.join(", ", children) + "]") + "}";
    }

    private static String on(String table, String alias) {
        return ", \"Relation Name\": \"" + table + "\", \"Alias\": \"" + alias + "\"";
    }

    private static String scan(Object rows) {
        return step("Seq Scan", rows, on("orders", "orders") + ", \"Filter\": \"x\"");
    }

    private static List<String> rules(String plan, String sql, long tableRows) throws Exception {
        QueryFeatures features = new SqlFeatureExtractor().extract(sql, List.of()).features();
        SchemaMetadata metadata = new SchemaMetadata(List.of(
                new TableMetadata(1, "public", "orders", Optional.of(tableRows), false, List.of())), List.of());
        return new PlanDiagnosisEngine().diagnose(new ExecutionPlanParser().parse("{\"Plan\": " + plan + "}", "18"),
                features, metadata, AnalysisOptions.DEFAULTS).stream().map(PlanFinding::ruleId).toList();
    }

    private static void assertFires(boolean fires, String rule, String plan, String sql, long rows) throws Exception {
        assertEquals(fires ? List.of(rule) : List.of(), rules(plan, sql, rows));
    }

    // ---- Sequential scan with a selective filter ----

    @ParameterizedTest
    @CsvSource({"10000, 1000, true", "10000, 1001, false", "10000, 999, true", "9999, 1, false", "10001, 1, true"})
    void aScanCountsFrom10000RowsWhenItKeepsATenth(long table, long kept, boolean fires) throws Exception {
        assertFires(fires, SCAN, scan(kept), FILTER, table);
    }

    /** With two workers, a step returns 2.4 times its own estimate; from four on, the leader does not help. */
    @ParameterizedTest
    @CsvSource({"2, 416, true", "2, 417, false", "4, 250, true", "4, 251, false"})
    void theRowsOfAllWorkersCount(int workers, long perWorker, boolean fires) throws Exception {
        String plan = step("Gather", 1, ", \"Workers Planned\": " + workers, scan(perWorker));
        assertFires(fires, SCAN, plan, FILTER, 10_000);
    }

    @ParameterizedTest
    @CsvSource({"50, true", "51, false"})
    void aLimitThatFindsEnoughRowsEndsTheScanEarly(long kept, boolean fires) throws Exception {
        assertFires(fires, SCAN, step("Limit", 50, "", scan(kept)), FILTER + " LIMIT 50", 100_000);
    }

    @Test
    void aScanNeedsAFilterThatAnIndexCouldServe() throws Exception {
        assertFires(false, SCAN, scan(1), "SELECT id FROM orders WHERE status <> 'PAID'", 100_000);
        assertFires(false, SCAN, step("Seq Scan", 1, on("orders", "orders")), FILTER, 100_000);
    }

    // ---- Sort under a LIMIT ----

    private static String sorted(long rows, String keys) {
        return step("Limit", 1, "", step("Sort", rows, ", \"Sort Key\": [" + keys + "]",
                step("Index Scan", rows, on("orders", "orders"))));
    }

    /** Many rows means 1,000 at least and ten times the LIMIT at least. */
    @ParameterizedTest
    @CsvSource({"20, 999, false", "20, 1000, true", "100, 1000, true", "101, 1009, false", "101, 1010, true",
        "0, 1000, true"})
    void aSortCountsFromManyRows(int limit, long rows, boolean fires) throws Exception {
        assertFires(fires, SORT, sorted(rows, "\"id\""), "SELECT id FROM orders ORDER BY id LIMIT " + limit, 1);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "\"o.id\" | true",
            "\"o.id DESC\", \"o.\\\"Odd name\\\" NULLS FIRST\" | true",
            "\"o.id DESC NULLS LAST\" | true",
            "\"o.id\", \"i.id\" | false",
            "\"lower(o.id)\" | false",
            "\"o.id COLLATE \\\"C\\\"\" | false",
            "\"((o.id)::text)\" | false",
            "'' | false"})
    void onlyColumnsOfOneTableCanComeFromAnIndex(String keys, boolean fires) throws Exception {
        assertFires(fires, SORT, sorted(5_000, keys), "SELECT o.id FROM orders o ORDER BY o.id LIMIT 1", 1);
    }

    @Test
    void aSortElsewhereIsNotReported() throws Exception {
        String sort = step("Sort", 5_000, ", \"Sort Key\": [\"id\"]", step("Index Scan", 5_000, ""));
        String sql = "SELECT id FROM orders ORDER BY id";
        assertFires(false, SORT, sort, sql + " LIMIT 1", 1);
        assertFires(false, SORT, step("Limit", 1, "", sort), sql, 1);
        assertFires(false, SORT, step("Limit", 1, "", step("Sort", 5_000, ", \"Sort Key\": [\"id\"]")),
                sql + " LIMIT 1", 1);
        assertFires(true, SORT, step("Limit", 1, "", step("Gather Merge", 1, ", \"Workers Planned\": 2", sort)),
                sql + " LIMIT 1", 1);
    }

    // ---- Nested loop ----

    private static String loop(long outerRows, String inner) {
        return step("Nested Loop", 1, "", step("Index Scan", outerRows, on("orders", "o")), inner);
    }

    @ParameterizedTest
    @CsvSource({"999, false", "1000, true"})
    void aLoopCountsFrom1000Lookups(long lookups, boolean fires) throws Exception {
        assertFires(fires, LOOP, loop(lookups, step("Index Scan", 1, on("items", "i"))), JOIN, 1);
        // The measured number counts more than the estimate.
        assertFires(fires, LOOP, loop(fires ? 1 : 5_000, step("Index Scan", 1, on("items", "i")
                + ", \"Actual Rows\": 1, \"Actual Loops\": " + lookups)), JOIN, 1);
    }

    @Test
    void aLoopThatALimitMayStopIsNotReportedUnlessMeasured() throws Exception {
        String sql = JOIN + " LIMIT 5";
        assertFires(false, LOOP, step("Limit", 5, "", loop(9_000, step("Index Scan", 1, on("items", "i")))), sql, 1);
        assertFires(true, LOOP, step("Limit", 5, "", loop(9_000, step("Index Scan", 1, on("items", "i")
                + ", \"Actual Rows\": 1, \"Actual Loops\": 1000"))), sql, 1);
    }

    @Test
    void aLoopOverSomethingElseThanATableIsNotReported() throws Exception {
        assertFires(false, LOOP, loop(9_000, step("Result", 1, "")), JOIN, 1);
        assertFires(false, LOOP, loop(9_000, step("Hash Join", 1, "", step("Index Scan", 1, on("items", "i")),
                step("Hash", 1, ""))), JOIN, 1);
        assertFires(false, LOOP, step("Nested Loop", 1, "", step("Index Scan", 9_000, on("items", "i"))), JOIN, 1);
        assertFires(false, LOOP, step("Hash Join", 1, "", step("Index Scan", 9_000, on("orders", "o")),
                step("Index Scan", 1, on("items", "i"))), JOIN, 1);
    }

    // ---- Wrong estimate ----

    private static String measured(Object estimated, Object actual, String... children) {
        return step("Index Scan", estimated, ", \"Actual Rows\": " + actual + ", \"Actual Loops\": 1", children);
    }

    @ParameterizedTest
    @CsvSource({"20, 100, true", "20, 99, false", "21, 104, false", "21, 105, true", "100, 20, true", "99, 1, false",
        "104, 21, false", "0, 100, true", "100, 0, true", "500, 500, false"})
    void anEstimateIsWrongFromAFactorOfFiveAnd100Rows(long estimated, long actual, boolean fires) throws Exception {
        assertFires(fires, GAP, measured(estimated, actual), FILTER, 1);
    }

    @Test
    void aStepThatALimitStoppedSaysNothingAboutTooFewRows() throws Exception {
        String sql = FILTER + " LIMIT 5";
        assertFires(false, GAP, step("Limit", 5, "", measured(5_000, 5)), sql, 1);
        assertFires(true, GAP, step("Limit", 5, "", measured(5, 5_000)), sql, 1);
        // A Sort reads everything, so the steps below it are complete.
        assertFires(true, GAP, step("Limit", 5, "", step("Sort", 5, "", measured(5_000, 5))), sql, 1);
    }

    @Test
    void theGapIsReportedAtItsLowestStep() throws Exception {
        assertFires(true, GAP, measured(1, 5_000, measured(1, 5_000)), FILTER, 1);
        assertFires(true, GAP, measured(1, 5_000, measured(5_000, 5_000)), FILTER, 1);
    }

    // ---- Bitmap scan ----

    private static String bitmap(String extra, String child) {
        return step("Bitmap Heap Scan", 1, on("orders", "orders") + extra, child);
    }

    @ParameterizedTest
    @CsvSource({"999, false", "1000, true"})
    void aBitmapScanCountsFrom1000Rows(long found, boolean fires) throws Exception {
        String index = step("Bitmap Index Scan", found, "");
        assertFires(fires, BITMAP, bitmap(", \"Filter\": \"x\"", index), FILTER, 1);
        assertFires(fires, BITMAP, step("Sort", 1, "", bitmap("", index)), FILTER, 1);
        assertFires(fires, BITMAP, bitmap("", step("BitmapAnd", 0, "", index, step("Bitmap Index Scan", 1, ""))),
                FILTER, 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"BitmapOr", "Bitmap Index Scan"})
    void aBitmapScanThatFindsExactlyItsRowsIsFine(String child) throws Exception {
        assertFires(false, BITMAP, bitmap("", step(child, 9_000, "")), FILTER, 1);
    }

    // ---- Several tables and workers ----

    /** Only the inner side of a join that is not parallel is read completely by every worker. */
    @Test
    void whoReadsWhichRowsDependsOnThePlaceInTheJoin() throws Exception {
        String other = step("Index Scan", 1, on("items", "i"));
        assertFires(true, SCAN, gathered("Nested Loop", other, scan(1_000)), FILTER, 10_000);
        assertFires(false, SCAN, gathered("Hash Join", scan(500), other), FILTER, 10_000);
        assertFires(false, SCAN, gathered("Append", other, scan(500)), FILTER, 10_000);
    }

    private static String gathered(String type, String... children) {
        return step("Gather", 1, ", \"Workers Planned\": 2", step(type, 1, "", children));
    }

    @Test
    void onlyConditionsOnTheScannedTableCount() throws Exception {
        String scan = step("Seq Scan", 1, on("orders", "o") + ", \"Filter\": \"x\"");
        String join = "SELECT o.id FROM items i JOIN orders o ON i.order_id = o.id WHERE ";
        assertFires(true, SCAN, scan, join + "o.status = 'PAID'", 100_000);
        assertFires(false, SCAN, scan, join + "i.id = 5", 100_000);
    }

    @ParameterizedTest
    @CsvSource({"i, i.order_id = o.id", "u, o.user_id = u.id"})
    void aLoopPointsAtTheJoinOfItsInnerTable(String alias, String condition) throws Exception {
        String sql = "SELECT o.id FROM orders o JOIN items i ON i.order_id = o.id JOIN users u ON o.user_id = u.id";
        PlanFinding finding = new PlanDiagnosisEngine().diagnose(new ExecutionPlanParser().parse("{\"Plan\": "
                        + loop(5_000, step("Index Scan", 1, on("x", alias))) + "}", "18"),
                new SqlFeatureExtractor().extract(sql, List.of()).features(),
                new SchemaMetadata(List.of(), List.of()), AnalysisOptions.DEFAULTS).get(0);
        assertEquals(List.of(condition), finding.sources().stream()
                .map(range -> sql.substring(range.start(), range.end())).toList());
    }
}
