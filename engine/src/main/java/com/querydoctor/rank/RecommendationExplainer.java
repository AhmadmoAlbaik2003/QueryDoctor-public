package com.querydoctor.rank;

import com.querydoctor.model.analysis.AnalysisProblem;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.analysis.RunMetrics;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.index.EvidenceLevel;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.model.index.Recommendation.Confidence;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.schema.IndexKey;
import com.querydoctor.model.schema.SchemaMetadata;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The Report Builder of Figure 3.8. Adds the evidence level, a confidence label and every known
 * source of doubt to each suggestion (Section 3.7.5), and builds the one report of a request.
 */
public final class RecommendationExplainer {

    /** A gain below this share is real for the planner, but hardly worth an index. */
    private static final double SMALL_GAIN = 0.10;

    private static final String NOT_TESTED = "Not tested, because HypoPG cannot be used. The gain is unknown.";
    private static final String TEST_FAILED = "The test of this index failed. The gain is unknown.";
    private static final String GAIN_IS_SMALL = "The estimated gain is small.";

    /** Doubts that no longer apply once the real index was measured. */
    public static final Set<String> ANSWERED_BY_A_MEASUREMENT = Set.of(NOT_TESTED, TEST_FAILED, GAIN_IS_SMALL);

    /**
     * @param metrics asked last, so that the time to build the report is part of it
     */
    public AnalysisReport build(AnalysisRequest request, AnalysisStatus status, Optional<AnalysisProblem> problem,
            Evidence evidence, Supplier<RunMetrics> metrics) {
        boolean sampleValues = !request.parameters().isEmpty();
        List<Recommendation> recommendations = evidence.metadata()
                .map(metadata -> explain(evidence.ranked(), evidence.findings(), metadata, sampleValues))
                .orElse(List.of());
        List<String> limitations = new ArrayList<>(evidence.limitations());
        if (evidence.baseline().isPresent()) {
            limitations.addAll(generalLimitations(
                    recommendations, sampleValues, request.options().noiseThreshold()));
        }
        return new AnalysisReport(request, status, problem, evidence.database(), evidence.baseline(),
                evidence.findings(), recommendations, evidence.dropped(), limitations, metrics.get());
    }

    /** What holds for every analysis of this kind. */
    private static List<String> generalLimitations(
            List<Recommendation> recommendations, boolean sampleValues, double noiseThreshold) {
        List<String> limitations = new ArrayList<>();
        if (sampleValues) {
            limitations.add("The statement was planned for the given sample values. PostgreSQL may use a "
                    + "generic plan for a prepared statement.");
        }
        long tested = recommendations.stream()
                .filter(r -> r.evaluation().orElseThrow().reduction().isPresent()).count();
        if (tested > 0) {
            limitations.add("Costs are planner estimates, not run times.");
        }
        if (tested > 1) {
            limitations.add(String.format(Locale.ROOT, "Gains within %.0f percentage points of each other count "
                    + "as equal. Among these, the index whose columns fit the conditions better comes first, even if "
                    + "it is larger.", 100 * noiseThreshold));
        }
        if (!recommendations.isEmpty()) {
            limitations.add("Only this statement was looked at. Other queries and the cost of writes "
                    + "also matter for the decision.");
        }
        return limitations;
    }

    /** @param sampleValues the query was planned with sample values for its placeholders */
    List<Recommendation> explain(List<CandidateEvaluation> ranked, List<PlanFinding> findings,
            SchemaMetadata metadata, boolean sampleValues) {
        return ranked.stream().map(e -> explain(e, findings, metadata, sampleValues)).toList();
    }

    private static Recommendation explain(CandidateEvaluation evaluation, List<PlanFinding> findings,
            SchemaMetadata metadata, boolean sampleValues) {
        boolean tested = evaluation.status() == EvaluationStatus.EVALUATED;
        List<String> warnings = new ArrayList<>(doubts(evaluation, findings, metadata));
        Confidence confidence = warnings.isEmpty() ? Confidence.MEDIUM : Confidence.LOW;
        if (tested && sampleValues) {
            warnings.add("The gain was estimated for the given sample values. Other values can give another result.");
        }
        writeCost(evaluation.candidate(), metadata).ifPresent(warnings::add);
        return new Recommendation(evaluation.candidate(), Optional.of(evaluation),
                tested ? EvidenceLevel.E2_HYPOTHETICAL : EvidenceLevel.E1_HEURISTIC, confidence, warnings);
    }

    /** Reasons why the recommendation itself may be wrong. Any of them lowers the confidence. */
    private static List<String> doubts(
            CandidateEvaluation evaluation, List<PlanFinding> findings, SchemaMetadata metadata) {
        List<String> doubts = new ArrayList<>();
        if (evaluation.status() == EvaluationStatus.UNAVAILABLE) {
            doubts.add(NOT_TESTED);
        } else if (evaluation.status() != EvaluationStatus.EVALUATED) {
            doubts.add(TEST_FAILED);
        }
        metadata.tables().stream().filter(t -> t.oid() == evaluation.candidate().relationOid()).forEach(table -> {
            if (table.estimatedRows().isEmpty()) {
                doubts.add(table.name() + " was never analyzed, so every estimate is a guess. Run ANALYZE first.");
            } else if (table.staleStatistics()) {
                doubts.add("Many rows of " + table.name() + " changed since its last ANALYZE, so the estimates "
                        + "may be wrong. Run ANALYZE first.");
            }
        });
        if (findings.stream().anyMatch(f -> f.ruleId().equals("RowEstimateGap"))) {
            doubts.add("The saved plan shows that row estimates are far off, so the estimated gain may be too.");
        }
        if (evaluation.reduction().orElse(1) < SMALL_GAIN) {
            doubts.add(GAIN_IS_SMALL);
        }
        return doubts;
    }

    /** HypoPG does not measure writes, so this names the effect without a number. */
    private static Optional<String> writeCost(IndexCandidate candidate, SchemaMetadata metadata) {
        Set<String> indexed = new HashSet<>();
        metadata.indexes().stream().filter(i -> i.tableOid() == candidate.relationOid()).forEach(index -> {
            index.keys().forEach(key -> indexed.add(key.expression()));
            indexed.addAll(index.includeColumns());
        });
        List<String> added = candidate.keys().stream().map(IndexKey::expression)
                .filter(column -> !indexed.contains(column)).toList();
        return added.isEmpty() ? Optional.empty() : Optional.of("No index contains " + String.join(", ", added)
                + " yet. Updates of " + (added.size() == 1 ? "this column" : "these columns")
                + " will become slower, because PostgreSQL must then change the indexes too (no HOT update).");
    }
}
