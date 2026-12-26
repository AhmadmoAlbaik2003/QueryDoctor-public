package com.querydoctor.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.analysis.RunMetrics;
import com.querydoctor.model.plan.EvidenceKind;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.plan.PlanNode;
import com.querydoctor.model.query.ColumnRef;
import com.querydoctor.model.query.Predicate;
import com.querydoctor.model.query.SortKey;
import com.querydoctor.model.query.TableRef;
import com.querydoctor.model.query.TextRange;
import com.querydoctor.model.query.TypedParameter;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.model.schema.TableMetadata;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DomainRecordsTest {

    private static PlanNode node(String type, PlanNode... children) {
        return new PlanNode(type, Optional.empty(), Optional.empty(), Optional.empty(), 0, 0, 0,
                Optional.empty(), Optional.empty(), false, false, 0, List.of(), List.of(children));
    }

    @Test
    void planNodesComeInDepthFirstOrder() {
        // The plan of Figure 2.3 and the order given in Section 2.10.1.
        PlanNode root = node("HashAggregate",
                node("Hash Join", node("Seq Scan"), node("Hash", node("Seq Scan"))));
        ExecutionPlan plan = new ExecutionPlan("18", EvidenceKind.ESTIMATED, root);

        assertEquals(List.of("HashAggregate", "Hash Join", "Seq Scan", "Hash", "Seq Scan"),
                plan.nodes().map(PlanNode::nodeType).toList());
        assertFalse(root.isLeaf());
        assertTrue(node("Seq Scan").isLeaf());
    }

    @Test
    void sqlAndValuesStayOutOfLogText() {
        AnalysisRequest request = new AnalysisRequest("r1", "SELECT 'secret'",
                List.of(new TypedParameter("text", "secret")), "p", 1, Optional.of("secret"),
                AnalysisOptions.DEFAULTS);
        AnalysisReport report = new AnalysisReport(request, AnalysisStatus.FAILED,
                Optional.empty(), Optional.empty(), Optional.empty(), List.of(), List.of(), List.of(), List.of(),
                new RunMetrics(Map.of(), 0));

        assertFalse(report.toString().contains("secret"));
        assertFalse(request.parameters().toString().contains("secret"));
    }

    @Test
    void recordsDoNotChangeWhenTheSourceListDoes() {
        List<String> limits = new ArrayList<>(List.of("one"));
        AnalysisReport report = new AnalysisReport(null, AnalysisStatus.PARTIAL,
                Optional.empty(), Optional.empty(), Optional.empty(), List.of(), List.of(), List.of(), limits,
                new RunMetrics(Map.of(), 0));
        limits.add("two");

        assertEquals(List.of("one"), report.limitations());
    }

    @Test
    void defaultNullOrderFollowsTheDirection() {
        ColumnRef column = new ColumnRef("orders", "created_at");
        TextRange range = new TextRange(0, 1);

        assertTrue(new SortKey(column, true, true, range).hasDefaultNullOrder());
        assertTrue(new SortKey(column, false, false, range).hasDefaultNullOrder());
        assertFalse(new SortKey(column, true, false, range).hasDefaultNullOrder());
    }

    @Test
    void impossibleValuesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new TextRange(-1, 1));
        assertThrows(IllegalArgumentException.class, () -> new TextRange(2, 1));
        assertEquals(2, new TextRange(2, 2).end());
        for (int[] limits : new int[][] {{0, 1, 0}, {1, 0, 0}, {1, 1, -1}}) {
            assertThrows(IllegalArgumentException.class, () -> new AnalysisOptions(limits[0], limits[1], limits[2],
                    0.02, 1_000, 10, Duration.ofSeconds(1)));
        }
        ColumnRef column = new ColumnRef("t", "a");
        TextRange range = new TextRange(0, 1);
        assertThrows(IllegalArgumentException.class,
                () -> new Predicate(Predicate.Kind.JOIN, column, "=", Optional.empty(), range));
        assertThrows(IllegalArgumentException.class,
                () -> new Predicate(Predicate.Kind.EQUALITY, column, "=", Optional.of(column), range));
    }

    @Test
    void aTableIsFoundByWhatPostgreSqlResolvedAndElseByName() {
        TableMetadata ours = new TableMetadata(1, "public", "t", Optional.empty(), false, List.of());
        TableMetadata theirs = new TableMetadata(2, "other", "t", Optional.empty(), false, List.of());
        TableRef bare = new TableRef(Optional.empty(), "t", "x");
        TableRef full = new TableRef(Optional.of("other"), "t", "x");
        SchemaMetadata byName = new SchemaMetadata(List.of(ours, theirs), List.of());

        assertEquals(Optional.empty(), byName.find(bare), "two tables have this name");
        assertEquals(Optional.of(theirs), byName.find(full));
        assertEquals(Optional.empty(), byName.find(new TableRef(Optional.empty(), "u", "u")));
        assertEquals(Optional.of(ours), new SchemaMetadata(List.of(ours, theirs), List.of(), Map.of("x", 1L)).find(bare));
        assertEquals(Optional.empty(), new SchemaMetadata(List.of(ours), List.of(), Map.of("x", 9L)).find(bare));
    }
}
