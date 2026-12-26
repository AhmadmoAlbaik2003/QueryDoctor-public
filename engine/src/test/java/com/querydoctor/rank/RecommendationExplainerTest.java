package com.querydoctor.rank;

import static com.querydoctor.model.SampleReports.BEST;
import static com.querydoctor.model.SampleReports.UNTESTED;
import static com.querydoctor.model.SampleReports.trial;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.model.SampleReports;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.analysis.RunMetrics;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.index.EvidenceLevel;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.model.index.Recommendation.Confidence;
import com.querydoctor.model.query.TypedParameter;
import com.querydoctor.model.schema.IndexKey;
import com.querydoctor.model.schema.IndexMetadata;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.model.schema.TableMetadata;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The whole report, with the limitations that hold for its kind of result (Section 3.7.5). */
class RecommendationExplainerTest {

    private static final TypedParameter SAMPLE = new TypedParameter("bigint", "128");

    private static AnalysisReport build(boolean withPlan, List<TypedParameter> samples, SchemaMetadata metadata,
            CandidateEvaluation... ranked) {
        AnalysisReport sample = SampleReports.completed();
        AnalysisRequest r = sample.request();
        AnalysisRequest request = new AnalysisRequest(r.requestId(), r.sql(), samples, r.profileId(),
                r.documentVersion(), r.savedPlan(), r.options());
        Evidence evidence = new Evidence(sample.database(), Optional.ofNullable(metadata),
                withPlan ? sample.baseline() : Optional.empty(), sample.findings(), List.of(ranked),
                sample.dropped(), List.of("From a stage."));
        return new RecommendationExplainer().build(request, AnalysisStatus.COMPLETED, Optional.empty(), evidence,
                () -> new RunMetrics(Map.of(), 4));
    }

    private static SchemaMetadata schema(IndexMetadata... indexes) {
        return new SchemaMetadata(
                List.of(new TableMetadata(16_384, "public", "orders", Optional.of(100_000L), false, List.of())),
                List.of(indexes));
    }

    private static void assertStarts(List<String> actual, String... starts) {
        assertEquals(starts.length, actual.size(), actual.toString());
        for (int i = 0; i < starts.length; i++) {
            assertTrue(actual.get(i).startsWith(starts[i]), actual.get(i));
        }
    }

    @Test
    void everythingThatWasFoundIsInTheReport() {
        AnalysisReport sample = SampleReports.completed();
        AnalysisReport report = build(true, List.of(), schema(), trial(BEST, 35.09));
        assertEquals(sample.database(), report.database());
        assertEquals(sample.baseline(), report.baseline());
        assertEquals(sample.findings(), report.findings());
        assertEquals(sample.dropped(), report.dropped());
        assertEquals(4, report.metrics().plannerCalls());
        assertEquals(BEST, report.recommendations().get(0).candidate());
    }

    @Test
    void theLimitationsFitTheResult() {
        CandidateEvaluation untested = CandidateEvaluation.notEvaluated(UNTESTED, EvaluationStatus.FAILED);
        assertStarts(build(true, List.of(), schema()).limitations(), "From a stage.");
        assertStarts(build(true, List.of(), schema(), untested).limitations(),
                "From a stage.", "Only this statement");
        assertStarts(build(true, List.of(), schema(), trial(BEST, 35), untested).limitations(),
                "From a stage.", "Costs are planner estimates", "Only this statement");
        assertStarts(build(true, List.of(SAMPLE), schema(), trial(BEST, 35), trial(UNTESTED, 90)).limitations(),
                "From a stage.", "The statement was planned for the given sample values",
                "Costs are planner estimates", "Gains within 2 percentage points", "Only this statement");
    }

    @Test
    void withoutAPlanOnlyTheStagesSpeak() {
        assertStarts(build(false, List.of(SAMPLE), null).limitations(), "From a stage.");
    }

    @Test
    void withoutTheCatalogNothingIsRecommended() {
        assertEquals(List.of(), build(false, List.of(), null, trial(BEST, 35)).recommendations());
    }

    @Test
    void withoutHypoPgTheGainIsUnknown() {
        Recommendation r = build(true, List.of(SAMPLE), schema(),
                CandidateEvaluation.notEvaluated(BEST, EvaluationStatus.UNAVAILABLE)).recommendations().get(0);
        assertEquals(EvidenceLevel.E1_HEURISTIC, r.evidenceLevel());
        assertEquals(Confidence.LOW, r.confidence());
        assertStarts(r.warnings(), "Not tested, because HypoPG cannot be used", "No index contains");
    }

    @Test
    void aGainOfExactlyTenPercentIsNotSmall() {
        CandidateEvaluation atLimit = new CandidateEvaluation(BEST, EvaluationStatus.EVALUATED,
                Optional.of(1000.0), Optional.of(900.0), Optional.empty(), true);
        CandidateEvaluation below = new CandidateEvaluation(BEST, EvaluationStatus.EVALUATED,
                Optional.of(1000.0), Optional.of(901.0), Optional.empty(), true);
        assertEquals(Confidence.MEDIUM,
                build(true, List.of(), schema(), atLimit).recommendations().get(0).confidence());
        assertEquals(Confidence.LOW, build(true, List.of(), schema(), below).recommendations().get(0).confidence());
    }

    @Test
    void theWriteCostNamesOnlyColumnsWithoutAnIndexOnTheSameTable() {
        IndexMetadata sameTable = index(16_384, "customer_id");
        IndexMetadata otherTable = index(99, "status");
        assertStarts(build(true, List.of(), schema(sameTable, otherTable), trial(BEST, 35))
                .recommendations().get(0).warnings(),
                "No index contains status, created_at yet. Updates of these columns");
    }

    private static IndexMetadata index(long table, String column) {
        return new IndexMetadata("i", table, "btree", List.of(IndexKey.column(column, false)), List.of(),
                Optional.empty(), true);
    }
}
