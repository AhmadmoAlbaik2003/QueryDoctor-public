package com.querydoctor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.candidate.CandidatePruner;
import com.querydoctor.candidate.IndexCandidateGenerator;
import com.querydoctor.coordinator.AnalysisCoordinator;
import com.querydoctor.db.BenchmarkRunner;
import com.querydoctor.db.CatalogReader;
import com.querydoctor.db.HypotheticalIndexEvaluator;
import com.querydoctor.db.SessionManager;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.index.EvidenceLevel;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.model.plan.EvidenceKind;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.plan.FindingSeverity;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.plan.PlanNode;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.schema.IndexKey;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.parse.SqlFeatureExtractor;
import com.querydoctor.parse.StaticAnalyzer;
import com.querydoctor.plan.ExecutionPlanParser;
import com.querydoctor.plan.PlanDiagnosisEngine;
import com.querydoctor.rank.CandidateRanker;
import com.querydoctor.rank.RecommendationExplainer;
import com.querydoctor.rpc.JsonRpcServer;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Compares the code with the figures of the report. When a test fails, either undo the change of the
 * name or correct the figure and docs/design-map.md as well.
 */
class ReportDesignTest {

    /** Figure 3.8. The class names are checked by the compiler, except for SqlParserAdapter, which is not public. */
    @Test
    void theComponentsAreWhereTheDesignMapSaysTheyAre() throws Exception {
        assertPackage("rpc", JsonRpcServer.class);
        assertPackage("coordinator", AnalysisCoordinator.class);
        assertPackage("parse", SqlFeatureExtractor.class, StaticAnalyzer.class,
                Class.forName("com.querydoctor.parse.SqlParserAdapter"));
        assertPackage("plan", ExecutionPlanParser.class, PlanDiagnosisEngine.class);
        assertPackage("candidate", IndexCandidateGenerator.class, CandidatePruner.class);
        assertPackage("rank", CandidateRanker.class, RecommendationExplainer.class);
        assertPackage("db", SessionManager.class, CatalogReader.class, HypotheticalIndexEvaluator.class,
                BenchmarkRunner.class);
    }

    /** Figure 3.11. An arrow to another type counts as a field with the name of its end. */
    @Test
    void theRecordsHaveTheFieldsOfTheClassDiagram() {
        assertFields(AnalysisRequest.class, "requestId: String", "sql: String", "parameters: List<TypedParameter>",
                "profileId: String", "documentVersion: int", "options: AnalysisOptions");
        assertFields(AnalysisReport.class, "status: AnalysisStatus", "limitations: List<String>",
                "request: AnalysisRequest", "baseline: ExecutionPlan [0..1]", "findings: List<PlanFinding>",
                "recommendations: List<Recommendation>");
        assertFields(ExecutionPlan.class, "serverVersion: String", "evidenceKind: EvidenceKind", "root: PlanNode");
        assertFields(PlanNode.class, "nodeType: String", "relationName: String [0..1]", "startupCost: double",
                "totalCost: double", "estimatedRows: double", "actualRowsPerLoop: Double [0..1]",
                "children: List<PlanNode>");
        assertFields(PlanFinding.class, "ruleId: String", "nodePath: String [0..1]", "evidence: String",
                "severity: FindingSeverity");
        assertFields(QueryFeatures.class, "tables: List<TableRef>", "predicates: List<Predicate>",
                "sortKeys: List<SortKey>", "projections: List<ColumnRef>", "limit: Long [0..1]");
        assertFields(SchemaMetadata.class, "tables: List<TableMetadata>", "indexes: List<IndexMetadata>");
        assertFields(Recommendation.class, "evidenceLevel: EvidenceLevel", "warnings: List<String>",
                "candidate: IndexCandidate", "evaluation: CandidateEvaluation [0..1]");
        assertFields(CandidateEvaluation.class, "status: EvaluationStatus", "baselineRootCost: Double [0..1]",
                "candidateRootCost: Double [0..1]", "estimatedSizeBytes: Long [0..1]", "candidateUsedInPlan: boolean",
                "candidate: IndexCandidate");
        assertFields(IndexCandidate.class, "relationOid: long", "accessMethod: String", "includeColumns: List<String>",
                "predicate: String [0..1]", "signature: String", "rationale: String", "keys: List<IndexKey>");
        assertFields(IndexKey.class, "expression: String", "opclass: String", "descending: boolean");
    }

    @Test
    void theTypesHaveTheMethodsOfTheClassDiagram() {
        assertMethod(ExecutionPlan.class, "nodes(): Stream<PlanNode>");
        assertMethod(PlanNode.class, "isLeaf(): boolean");
        assertMethod(CandidateEvaluation.class, "reduction(): OptionalDouble");
        assertMethod(IndexCandidate.class, "toDdl(): String");
        assertTrue(IndexCandidateGenerator.class.isInterface());
        assertMethod(IndexCandidateGenerator.class,
                "generate(QueryFeatures, List<PlanFinding>, SchemaMetadata): CandidateSet");
    }

    @Test
    void theEnumerationsHaveTheValuesOfTheClassDiagram() {
        assertValues(AnalysisStatus.values(), "COMPLETED", "PARTIAL", "UNSUPPORTED", "FAILED", "CANCELLED");
        assertValues(EvidenceLevel.values(), "E1_HEURISTIC", "E2_HYPOTHETICAL", "E3_BENCHMARKED");
        assertValues(EvaluationStatus.values(), "EVALUATED", "UNAVAILABLE", "FAILED", "SKIPPED_BUDGET");
        assertValues(EvidenceKind.values(), "ESTIMATED", "MEASURED");
        assertValues(FindingSeverity.values(), "INFO", "WARNING");
    }

    private static void assertPackage(String name, Class<?>... types) {
        for (Class<?> type : types) {
            assertEquals("com.querydoctor." + name, type.getPackageName(), type.getSimpleName());
        }
    }

    /** The figure shows only the central fields, so the record may have more. */
    private static void assertFields(Class<? extends Record> type, String... drawn) {
        List<String> fields = Stream.of(type.getRecordComponents())
                .map(field -> field.getName() + ": " + umlName(field.getGenericType())).toList();
        for (String field : drawn) {
            assertTrue(fields.contains(field), type.getSimpleName() + " has no field " + field + " but " + fields);
        }
    }

    private static void assertMethod(Class<?> type, String drawn) {
        List<String> methods = Stream.of(type.getDeclaredMethods()).map(ReportDesignTest::umlName).toList();
        assertTrue(methods.contains(drawn), type.getSimpleName() + " has no method " + drawn + " but " + methods);
    }

    private static void assertValues(Enum<?>[] values, String... drawn) {
        assertEquals(List.of(drawn), Arrays.stream(values).map(Enum::name).toList());
    }

    private static String umlName(Method method) {
        return method.getName() + Stream.of(method.getGenericParameterTypes()).map(ReportDesignTest::umlName)
                .collect(Collectors.joining(", ", "(", ")")) + ": " + umlName(method.getGenericReturnType());
    }

    /** The type as the figure writes it: without packages, and an Optional as [0..1]. */
    private static String umlName(Type type) {
        return type.getTypeName().replaceAll("[a-z]+\\.", "").replaceAll("^Optional<(.*)>$", "$1 [0..1]");
    }
}
