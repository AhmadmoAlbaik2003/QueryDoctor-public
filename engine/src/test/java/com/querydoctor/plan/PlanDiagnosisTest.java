package com.querydoctor.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.plan.FindingSeverity;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.model.schema.TableMetadata;
import com.querydoctor.parse.SqlFeatureExtractor;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Runs the rules on plans recorded from the test database in {@code db/}. Names ending in -1m
 * come from the database with 1,000,000 orders, all others from the one with 100,000.
 */
class PlanDiagnosisTest {

    private static final String RUNNING_QUERY = """
            SELECT id, total_amount, created_at FROM orders
            WHERE customer_id = 128 AND status = 'PAID'
              AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
            ORDER BY created_at DESC LIMIT 20""";
    private static final String ITEMS_OF_CUSTOMER = "SELECT o.id, i.quantity FROM orders o "
            + "JOIN order_items i ON i.order_id = o.id WHERE o.customer_id = ";

    static String plan(String name) throws Exception {
        try (InputStream in = PlanDiagnosisTest.class.getResourceAsStream("/plans/" + name + ".json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static List<PlanFinding> diagnose(String planJson, String sql, long orders) throws Exception {
        QueryFeatures features = new SqlFeatureExtractor().extract(sql, List.of()).features();
        SchemaMetadata metadata = new SchemaMetadata(List.of(
                table("orders", orders), table("order_items", 3 * orders), table("products", 1_000)), List.of());
        return new PlanDiagnosisEngine().diagnose(new ExecutionPlanParser().parse(planJson, "18.7"),
                features, metadata, AnalysisOptions.DEFAULTS);
    }

    private static TableMetadata table(String name, long rows) {
        return new TableMetadata(1, "public", name, Optional.of(rows), false, List.of());
    }

    private static List<PlanFinding> recorded(String name, String sql) throws Exception {
        return diagnose(plan(name), sql, name.endsWith("-1m") ? 1_000_000 : 100_000);
    }

    private static List<String> rules(List<PlanFinding> findings) {
        return findings.stream().map(PlanFinding::ruleId).toList();
    }

    private static List<String> sourceTexts(PlanFinding finding, String sql) {
        return finding.sources().stream().map(r -> sql.substring(r.start(), r.end())).toList();
    }

    @Test
    void runningQueryGivesTheTwoFindingsOfTable310() throws Exception {
        List<PlanFinding> findings = recorded("running-query", RUNNING_QUERY);

        assertEquals(List.of("SortUnderLimit", "SeqScanSelectiveFilter"), rules(findings));
        PlanFinding sort = findings.get(0);
        assertEquals(Optional.of("Limit/Sort"), sort.nodePath());
        assertEquals(List.of("created_at"), sourceTexts(sort, RUNNING_QUERY));
        PlanFinding scan = findings.get(1);
        assertEquals(Optional.of("Limit/Sort/Seq Scan"), scan.nodePath());
        assertEquals(List.of("customer_id = 128", "status = 'PAID'",
                "created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'"), sourceTexts(scan, RUNNING_QUERY));
        assertTrue(scan.evidence().contains("100,000") && scan.evidence().contains("2,194"), scan.evidence());
        assertFalse(scan.evidence().contains("PAID"));
    }

    @Test
    void parallelWorkersDoNotHideTheSort() throws Exception {
        List<PlanFinding> findings = recorded("running-query-1m", RUNNING_QUERY);

        assertEquals(List.of("SortUnderLimit", "SeqScanSelectiveFilter"), rules(findings));
        assertEquals(Optional.of("Limit/Gather Merge/Sort"), findings.get(0).nodePath());
        // The plan shows 4,267 rows per worker. The Gather Merge above confirms 10,240 in total.
        assertTrue(findings.get(0).evidence().contains("10,241"), findings.get(0).evidence());
    }

    @Test
    void theBestIndexLeavesNothingToReport() throws Exception {
        assertEquals(List.of(), recorded("running-query-best-index", RUNNING_QUERY));
    }

    @Test
    void aSortStoppedByTheLimitIsNotAnEstimateGap() throws Exception {
        // The Sort returned 20 of 2,194 estimated rows, but only because the LIMIT stopped it.
        assertEquals(List.of("SortUnderLimit", "SeqScanSelectiveFilter"),
                rules(recorded("running-query-analyzed", RUNNING_QUERY)));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "seq-scan-unselective | SELECT id FROM orders WHERE status = 'PAID'",
            "seq-scan-small-table | SELECT id FROM products WHERE price < 10",
            "seq-scan-stops-early | SELECT id FROM orders WHERE customer_id = 128 LIMIT 20",
            "limit-cuts-rows      | SELECT id FROM orders WHERE status = 'PAID' LIMIT 20",
            "bitmap-exact         | SELECT region FROM orders WHERE customer_id = 128 AND status = 'PAID'"})
    void rulesStaySilentOnHarmlessPlans(String name, String sql) throws Exception {
        assertEquals(List.of(), recorded(name, sql));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "seq-scan-rare-limit | SELECT id FROM orders WHERE customer_id = 1500 LIMIT 100",
            "sort-few-rows | SELECT id FROM orders WHERE customer_id = 1500 ORDER BY created_at DESC LIMIT 20",
            "sort-without-limit | SELECT id FROM orders WHERE customer_id = 128 ORDER BY created_at DESC"})
    void onlyTheScanIsReported(String name, String sql) throws Exception {
        assertEquals(List.of("SeqScanSelectiveFilter"), rules(recorded(name, sql)));
    }

    @Test
    void aParallelHashJoinReportsOnlyTheFilteredScan() throws Exception {
        List<PlanFinding> findings = recorded("hash-join-1m", ITEMS_OF_CUSTOMER + "128");

        assertEquals(List.of("SeqScanSelectiveFilter"), rules(findings));
        assertEquals(Optional.of("Gather/Hash Join/Hash[1]/Seq Scan"), findings.get(0).nodePath());
        // 14,986 rows per worker are 35,966 in total.
        assertTrue(findings.get(0).evidence().contains("35,966"), findings.get(0).evidence());
    }

    @Test
    void manyLookupsInANestedLoop() throws Exception {
        String sql = ITEMS_OF_CUSTOMER + "128";
        List<PlanFinding> findings = recorded("nested-loop-many", sql);

        assertEquals(List.of("NestedLoopManyLookups", "SeqScanSelectiveFilter"), rules(findings));
        assertEquals(FindingSeverity.INFO, findings.get(0).severity());
        assertEquals(List.of("i.order_id = o.id"), sourceTexts(findings.get(0), sql));

        assertEquals(List.of("SeqScanSelectiveFilter"),
                rules(recorded("nested-loop-few", ITEMS_OF_CUSTOMER + "1500")));
    }

    @Test
    void lookupsWithoutAnIndexAreAWarning() throws Exception {
        String json = """
                [{"Plan": {"Node Type": "Nested Loop", "Startup Cost": 0, "Total Cost": 9, "Plan Rows": 5000, "Plans": [
                  {"Node Type": "Index Scan", "Relation Name": "orders", "Alias": "o",
                   "Startup Cost": 0, "Total Cost": 1, "Plan Rows": 5000},
                  {"Node Type": "Materialize", "Startup Cost": 0, "Total Cost": 1, "Plan Rows": 50, "Plans": [
                    {"Node Type": "Seq Scan", "Relation Name": "order_items", "Alias": "i",
                     "Startup Cost": 0, "Total Cost": 1, "Plan Rows": 50}]}]}}]""";
        List<PlanFinding> findings = diagnose(json, ITEMS_OF_CUSTOMER + "128", 100_000);

        assertEquals(List.of("NestedLoopManyLookups"), rules(findings));
        assertEquals(FindingSeverity.WARNING, findings.get(0).severity());
        assertTrue(findings.get(0).evidence().contains("order_items about 5,000 times without an index"));
    }

    @Test
    void aLargeEstimateGapIsReported() throws Exception {
        List<PlanFinding> findings = recorded("estimate-gap", "SELECT region FROM orders "
                + "WHERE id <= 5000 AND created_at < TIMESTAMPTZ '2025-02-05 00:00:00+00'");

        assertEquals(List.of("RowEstimateGap"), rules(findings));
        assertTrue(findings.get(0).evidence().contains("expected about 255 rows but got 4,930"));
    }

    @Test
    void onlyTheStepThatCausesTheGapIsReported() throws Exception {
        String json = """
                [{"Plan": {"Node Type": "Hash Join", "Startup Cost": 0, "Total Cost": 9, "Plan Rows": 10,
                  "Actual Rows": 9000, "Actual Loops": 1, "Plans": [
                  {"Node Type": "Seq Scan", "Relation Name": "orders", "Alias": "o", "Startup Cost": 0,
                   "Total Cost": 1, "Plan Rows": 10, "Actual Rows": 9000, "Actual Loops": 1},
                  {"Node Type": "Hash", "Startup Cost": 0, "Total Cost": 1, "Plan Rows": 9000,
                   "Actual Rows": 0, "Actual Loops": 0}]}}]""";
        List<PlanFinding> findings = diagnose(json, ITEMS_OF_CUSTOMER + "128", 100_000);

        assertEquals(List.of(Optional.of("Hash Join/Seq Scan[0]")),
                findings.stream().map(PlanFinding::nodePath).toList());
    }

    @Test
    void aBitmapScanThatFiltersOrFeedsASortIsReported() throws Exception {
        List<PlanFinding> findings = recorded("running-query-bitmap", RUNNING_QUERY);

        assertEquals(List.of("SortUnderLimit", "BitmapHeapScan"), rules(findings));
        assertEquals(FindingSeverity.INFO, findings.get(1).severity());
    }

    @Test
    void combiningTwoIndexesIsReportedUnlessTheyFindFewRows() throws Exception {
        String json = """
                [{"Plan": {"Node Type": "Bitmap Heap Scan", "Relation Name": "orders", "Alias": "orders",
                  "Startup Cost": 0, "Total Cost": 9, "Plan Rows": 40, "Plans": [
                  {"Node Type": "BitmapAnd", "Startup Cost": 0, "Total Cost": 5, "Plan Rows": 0, "Plans": [
                    {"Node Type": "Bitmap Index Scan", "Startup Cost": 0, "Total Cost": 1, "Plan Rows": 90},
                    {"Node Type": "Bitmap Index Scan", "Startup Cost": 0, "Total Cost": 1, "Plan Rows": 7000}
                  ]}]}}]""";
        String sql = "SELECT id FROM orders WHERE customer_id = 1500 AND region = 'west'";

        assertEquals(List.of("BitmapHeapScan"), rules(diagnose(json, sql, 100_000)));
        assertEquals(List.of(), rules(diagnose(json.replace("7000", "700"), sql, 100_000)));
    }

    @Test
    void rulesStaySilentWhenTheTableIsUnknown() throws Exception {
        String sql = "SELECT id FROM orders WHERE customer_id = 128 ORDER BY created_at DESC";
        QueryFeatures features = new SqlFeatureExtractor().extract(sql, List.of()).features();
        SchemaMetadata neverAnalyzed = new SchemaMetadata(
                List.of(new TableMetadata(1, "public", "orders", Optional.empty(), false, List.of())), List.of());

        assertEquals(List.of(), new PlanDiagnosisEngine().diagnose(
                new ExecutionPlanParser().parse(plan("sort-without-limit"), "18.7"),
                features, neverAnalyzed, AnalysisOptions.DEFAULTS));
    }
}
