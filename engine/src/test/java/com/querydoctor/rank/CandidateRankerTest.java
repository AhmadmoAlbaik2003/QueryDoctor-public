package com.querydoctor.rank;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.DroppedCandidate;
import com.querydoctor.model.index.DroppedCandidate.Reason;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.index.EvidenceLevel;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.model.index.Recommendation.Confidence;
import com.querydoctor.model.plan.FindingSeverity;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.schema.ColumnMetadata;
import com.querydoctor.model.schema.IndexKey;
import com.querydoctor.model.schema.IndexMetadata;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.model.schema.TableMetadata;
import com.querydoctor.rank.CandidateRanker.Ranking;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class CandidateRankerTest {

    private static IndexCandidate candidate(String column) {
        return new IndexCandidate(1, "t", "btree", List.of(IndexKey.column(column, false)),
                List.of(), Optional.empty(), column, "");
    }

    /** A trial against a baseline cost of 1,000. */
    private static CandidateEvaluation trial(String column, double cost, long size) {
        return new CandidateEvaluation(candidate(column), EvaluationStatus.EVALUATED,
                Optional.of(1000.0), Optional.of(cost), Optional.of(size), true);
    }

    private static Ranking rank(CandidateEvaluation... evaluations) {
        return new CandidateRanker(0.02).rank(List.of(evaluations));
    }

    private static String ranked(Ranking ranking) {
        return ranking.ranked().stream().map(e -> e.candidate().signature()).collect(Collectors.joining(" "));
    }

    private static Map<String, Reason> dropped(Ranking ranking) {
        return ranking.dropped().stream().collect(
                Collectors.toMap(d -> d.candidate().signature(), DroppedCandidate::reason));
    }

    // ---- Ranking ----

    @Test
    void theLargestGainComesFirst() {
        assertEquals("b c a", ranked(rank(trial("a", 600, 1), trial("b", 100, 3), trial("c", 300, 2))));
    }

    @Test
    void gainsWithinTheNoiseKeepTheOrderOfTheShortlist() {
        // a, b and d are within 2 points of the best one, c is not.
        assertEquals("a b d c", ranked(rank(
                trial("a", 35, 9), trial("b", 36, 8), trial("c", 45, 1), trial("d", 20, 7))));
    }

    @Test
    void gainsBelowTheNoiseAreNotRecommended() {
        CandidateEvaluation ignored = new CandidateEvaluation(candidate("ignored"), EvaluationStatus.EVALUATED,
                Optional.of(1000.0), Optional.of(1000.0), Optional.of(1L), false);
        Ranking ranking = rank(trial("tiny", 981, 1), ignored, trial("limit", 979, 1));

        assertEquals("limit", ranked(ranking));
        assertEquals(Map.of("tiny", Reason.NO_SHOWN_BENEFIT, "ignored", Reason.NO_SHOWN_BENEFIT), dropped(ranking));
        assertTrue(ranking.dropped().stream().allMatch(d -> d.evaluation().isPresent()));
    }

    @Test
    void aCandidateThatIsWorseAndNotSmallerIsRemoved() {
        Ranking ranking = rank(trial("best", 100, 5), trial("worse", 500, 5), trial("smaller", 500, 4));

        assertEquals("best smaller", ranked(ranking));
        assertEquals(Map.of("worse", Reason.DOMINATED), dropped(ranking));
        assertEquals("Tested at 50.0% lower cost, but (best) reaches 90.0% and is not larger.",
                ranking.dropped().get(0).detail());
    }

    @Test
    void untestedCandidatesStayAndComeLast() {
        assertEquals("b a c", ranked(rank(
                CandidateEvaluation.notEvaluated(candidate("a"), EvaluationStatus.FAILED), trial("b", 900, 1),
                CandidateEvaluation.notEvaluated(candidate("c"), EvaluationStatus.FAILED))));
    }

    // ---- Explanation ----

    private static Recommendation explain(CandidateEvaluation evaluation, Optional<Long> rows, boolean stale,
            List<PlanFinding> findings, boolean samples) {
        TableMetadata table = new TableMetadata(1, "public", "t", rows, stale,
                List.of(new ColumnMetadata("a", "int", true)));
        IndexMetadata existing = new IndexMetadata("i", 1, "btree", List.of(IndexKey.column("indexed", false)),
                List.of("included"), Optional.empty(), true);
        return new RecommendationExplainer().explain(List.of(evaluation), findings,
                new SchemaMetadata(List.of(table), List.of(existing)), samples).get(0);
    }

    private static void assertWarnings(Recommendation actual, Confidence confidence, String... starts) {
        assertEquals(confidence, actual.confidence());
        assertEquals(starts.length, actual.warnings().size(), actual.warnings().toString());
        for (int i = 0; i < starts.length; i++) {
            assertTrue(actual.warnings().get(i).startsWith(starts[i]), actual.warnings().get(i));
        }
    }

    @Test
    void aCleanTrialHasMediumConfidence() {
        Recommendation clean = explain(trial("indexed", 100, 1), Optional.of(10L), false, List.of(), false);
        assertWarnings(clean, Confidence.MEDIUM);
        assertEquals(EvidenceLevel.E2_HYPOTHETICAL, clean.evidenceLevel());
        assertWarnings(explain(trial("included", 100, 1), Optional.of(10L), false, List.of(), true),
                Confidence.MEDIUM, "The gain was estimated for the given sample values");
        assertWarnings(explain(trial("a", 100, 1), Optional.of(10L), false, List.of(), false),
                Confidence.MEDIUM, "No index contains a yet. Updates of this column");
    }

    @Test
    void everyDoubtLowersTheConfidence() {
        CandidateEvaluation good = trial("indexed", 100, 1);
        PlanFinding gap = new PlanFinding(
                "RowEstimateGap", Optional.of("Seq Scan"), "", FindingSeverity.WARNING, List.of());

        assertWarnings(explain(good, Optional.empty(), false, List.of(), false),
                Confidence.LOW, "t was never analyzed");
        assertWarnings(explain(good, Optional.of(10L), true, List.of(), false),
                Confidence.LOW, "Many rows of t changed");
        assertWarnings(explain(good, Optional.of(10L), false, List.of(gap), false),
                Confidence.LOW, "The saved plan shows");
        assertWarnings(explain(trial("indexed", 950, 1), Optional.of(10L), false, List.of(), false),
                Confidence.LOW, "The estimated gain is small");
        Recommendation failed = explain(CandidateEvaluation.notEvaluated(candidate("indexed"),
                EvaluationStatus.FAILED), Optional.of(10L), false, List.of(), true);
        assertWarnings(failed, Confidence.LOW, "The test of this index failed");
        assertEquals(EvidenceLevel.E1_HEURISTIC, failed.evidenceLevel());
    }

    /** Quarters are exact in binary, so these gains lie exactly on the limit. */
    @Test
    void aDifferenceOfExactlyTheNoiseIsNoDifference() {
        CandidateRanker ranker = new CandidateRanker(0.25);
        assertEquals("a b", ranked(ranker.rank(List.of(trial("a", 500, 5), trial("b", 250, 5)))));
        assertEquals("a", ranked(ranker.rank(List.of(trial("a", 750, 5)))));
    }

    @Test
    void theReasonTellsASmallGainFromAnUnusedIndex() {
        CandidateEvaluation unused = new CandidateEvaluation(candidate("unused"), EvaluationStatus.EVALUATED,
                Optional.of(1000.0), Optional.of(1000.0), Optional.of(1L), false);
        assertEquals(List.of("Tested, but the estimated gain is too small to count.",
                        "Tested, but the planner would not use it."),
                rank(trial("tiny", 990, 1), unused).dropped().stream().map(DroppedCandidate::detail).toList());
    }

    @Test
    void doubtsAboutAnotherTableDoNotCount() {
        List<ColumnMetadata> columns = List.of(new ColumnMetadata("a", "int", true));
        SchemaMetadata metadata = new SchemaMetadata(List.of(
                new TableMetadata(1, "public", "t", Optional.of(10L), false, columns),
                new TableMetadata(2, "public", "other", Optional.empty(), false, columns)), List.of());
        assertEquals(Confidence.MEDIUM, new RecommendationExplainer().explain(List.of(trial("a", 100, 1)), List.of(),
                metadata, false).get(0).confidence());
    }
}
