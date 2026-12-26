package com.querydoctor.coordinator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.model.benchmark.BenchmarkMeasurement;
import com.querydoctor.model.benchmark.BenchmarkMeasurement.Timing;
import com.querydoctor.model.benchmark.BenchmarkResult;
import com.querydoctor.model.index.EvidenceLevel;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.model.index.Recommendation.Confidence;
import com.querydoctor.model.schema.IndexKey;
import com.querydoctor.rank.RecommendationExplainer;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Which confidence a measured index gets (Section 3.7.5). */
class BenchmarkConfidenceTest {

    private static final IndexCandidate A = new IndexCandidate(1, "t", "btree",
            List.of(IndexKey.column("a", false)), List.of(), Optional.empty(), "a", "");
    private static final Recommendation E1 =
            new Recommendation(A, Optional.empty(), EvidenceLevel.E1_HEURISTIC, Confidence.LOW, List.of("old"));

    private static BenchmarkResult result(List<Double> without, List<Double> with, boolean used) {
        return BenchmarkConfidence.result(E1, new BenchmarkMeasurement(
                A, Timing.of(without), Timing.of(with), 100, 10, used, 8192, 1), 0.02);
    }

    @Test
    void clearGainIsHigh() {
        BenchmarkResult result = result(
                List.of(9.0, 10.0, 10.0, 10.0, 11.0), List.of(1.0, 2.0, 2.0, 2.0, 3.0), true);
        assertEquals(EvidenceLevel.E3_BENCHMARKED, result.recommendation().evidenceLevel());
        assertEquals(Confidence.HIGH, result.recommendation().confidence());
        assertEquals("old", result.recommendation().warnings().get(0));
        assertEquals(Optional.empty(), result.predicted());
    }

    @Test
    void overlappingGainIsMedium() {
        assertEquals(Confidence.MEDIUM,
                result(List.of(1.0, 6.0, 12.0), List.of(1.0, 4.0, 11.0), true).recommendation().confidence());
    }

    /** One run each never overlaps, but says little. */
    @Test
    void fewRunsAreNeverHigh() {
        BenchmarkResult result = result(List.of(9.0, 10.0, 11.0, 12.0), List.of(1.0, 2.0, 3.0, 4.0), true);
        assertEquals(Confidence.MEDIUM, result.recommendation().confidence());
        assertTrue(result.recommendation().warnings().stream().anyMatch(w -> w.contains("4 timed runs")));
    }

    @Test
    void whatTheMeasurementAnswersIsNoLongerInDoubt() {
        for (String answered : RecommendationExplainer.ANSWERED_BY_A_MEASUREMENT) {
            Recommendation before = new Recommendation(A, Optional.empty(), EvidenceLevel.E1_HEURISTIC,
                    Confidence.LOW, List.of(answered, "old"));
            List<String> after = BenchmarkConfidence.result(before, new BenchmarkMeasurement(
                    A, Timing.of(List.of(9.0)), Timing.of(List.of(1.0)), 100, 10, true, 8192, 1), 0.02)
                    .recommendation().warnings();
            assertTrue(!after.contains(answered) && after.contains("old"), after.toString());
        }
    }

    @Test
    void noGainSlowerOrUnusedIsLow() {
        assertLow(result(List.of(10.0), List.of(9.9), true), "no measurable difference");
        assertLow(result(List.of(10.0), List.of(12.0), true), "slower");
        assertLow(result(List.of(10.0), List.of(1.0), false), "did not use");
    }

    private static void assertLow(BenchmarkResult result, String warning) {
        assertEquals(Confidence.LOW, result.recommendation().confidence());
        assertTrue(result.recommendation().warnings().stream().anyMatch(w -> w.contains(warning)));
    }
}
