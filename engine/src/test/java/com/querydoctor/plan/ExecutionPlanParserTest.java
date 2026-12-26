package com.querydoctor.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.model.plan.EvidenceKind;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.plan.PlanNode;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ExecutionPlanParserTest {

    private static final String STEP =
            "\"Node Type\": \"Result\", \"Startup Cost\": 0, \"Total Cost\": 1, \"Plan Rows\": 1";

    private static ExecutionPlan parse(String json) throws PlanFormatException {
        return new ExecutionPlanParser().parse(json, "18.7");
    }

    @Test
    void readsAnEstimatedPlan() throws Exception {
        ExecutionPlan plan = parse(PlanDiagnosisTest.plan("running-query-1m"));
        List<PlanNode> nodes = plan.nodes().toList();

        assertEquals(EvidenceKind.ESTIMATED, plan.evidenceKind());
        assertEquals(List.of("Limit", "Gather Merge", "Sort", "Seq Scan"),
                nodes.stream().map(PlanNode::nodeType).toList());
        assertEquals(17897.30, plan.root().totalCost());
        assertEquals(2, nodes.get(1).workersPlanned());
        assertEquals(List.of("created_at DESC"), nodes.get(2).sortKeys());
        PlanNode scan = nodes.get(3);
        assertEquals(Optional.of("orders"), scan.relationName());
        assertTrue(scan.filtered() && scan.parallelAware());
        assertEquals(Optional.empty(), scan.actualRowsPerLoop());
    }

    @Test
    void readsAMeasuredPlan() throws Exception {
        ExecutionPlan plan = parse(PlanDiagnosisTest.plan("running-query-analyzed"));

        assertEquals(EvidenceKind.MEASURED, plan.evidenceKind());
        assertEquals(Optional.of(2269.0), plan.nodes().toList().get(2).actualRowsPerLoop());
    }

    @Test
    void theNameOfAHypotheticalIndexIsKept() throws Exception {
        PlanNode scan = parse(PlanDiagnosisTest.plan("running-query-best-index")).nodes().toList().get(1);

        assertTrue(scan.indexName().orElseThrow().contains("btree_orders_customer_id_status_created_at"));
    }

    @Test
    void aStepThatNeverRanHasNoActualRows() throws Exception {
        PlanNode root = parse("[{\"Plan\": {" + STEP + ", \"Actual Rows\": 0, \"Actual Loops\": 0}}]").root();

        assertEquals(Optional.empty(), root.actualRowsPerLoop());
        assertEquals(Optional.of(0.0), root.actualLoops());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not json", "{", "[]", "{}", "null", "[{\"Plan\": 5}]",
            "[{\"Plan\": {\"Node Type\": \"Result\"}}]",
            "[{\"Plan\": {\"Startup Cost\": 0, \"Total Cost\": 1, \"Plan Rows\": 1}}]",
            "[{\"Plan\": {" + STEP + "}}, {\"Plan\": {" + STEP + "}}]"})
    void unusablePlansAreRejected(String json) {
        assertThrows(PlanFormatException.class, () -> parse(json));
    }

    @Test
    void aMissingCostIsNotReadAsZero() {
        String costsOff = "[{\"Plan\": {\"Node Type\": \"Seq Scan\", \"Relation Name\": \"orders\"}}]";
        PlanFormatException e = assertThrows(PlanFormatException.class, () -> parse(costsOff));

        assertTrue(e.getMessage().contains("COSTS OFF"));
    }

    @Test
    void anInfiniteNumberIsRefused() {
        assertThrows(PlanFormatException.class, () -> parse("{\"Plan\": {\"Node Type\": \"Result\", "
                + "\"Startup Cost\": 0, \"Total Cost\": 1e400, \"Plan Rows\": 1}}"));
    }

    @Test
    void anErrorNeverRepeatsThePlanText() {
        PlanFormatException e = assertThrows(PlanFormatException.class, () -> parse("{\"Filter\": 'secret'"));

        assertFalse(e.getMessage().contains("secret"));
        assertEquals(null, e.getCause());
    }

    @Test
    void deepAndLargePlansAreRefusedInsteadOfCrashing() throws Exception {
        assertEquals(100, parse(nested(100)).nodes().count());
        assertThrows(PlanFormatException.class, () -> parse(nested(101)));
        assertThrows(PlanFormatException.class, () -> parse(nested(50_000)));
        assertThrows(PlanFormatException.class, () -> parse(" ".repeat(ExecutionPlanParser.MAX_LENGTH + 1)));
    }

    private static String nested(int depth) {
        return "[{\"Plan\": " + ("{" + STEP + ", \"Plans\": [").repeat(depth - 1)
                + "{" + STEP + "}" + "]}".repeat(depth - 1) + "}]";
    }
}
