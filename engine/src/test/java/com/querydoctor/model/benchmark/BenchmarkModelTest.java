package com.querydoctor.model.benchmark;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.benchmark.BenchmarkMeasurement.Timing;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.index.EvidenceLevel;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.model.index.Recommendation.Confidence;
import com.querydoctor.model.schema.IndexKey;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class BenchmarkModelTest {

    static final IndexCandidate A = new IndexCandidate(1, "t", "btree", List.of(IndexKey.column("a", false)),
            List.of(), Optional.empty(), "a", "");

    @Test
    void medianAndQuartilesInterpolate() {
        Timing odd = Timing.of(List.of(5.0, 1.0, 3.0, 2.0, 4.0));
        assertEquals(3.0, odd.medianMillis());
        assertEquals(2.0, odd.lowerQuartileMillis());
        assertEquals(4.0, odd.upperQuartileMillis());
        assertEquals(2.0, odd.iqrMillis());

        Timing even = Timing.of(List.of(4.0, 1.0, 3.0, 2.0));
        assertEquals(2.5, even.medianMillis());
        assertEquals(1.75, even.lowerQuartileMillis());
        assertEquals(3.25, even.upperQuartileMillis());

        Timing one = Timing.of(List.of(7.0));
        assertEquals(7.0, one.medianMillis());
        assertEquals(0.0, one.iqrMillis());
        assertThrows(IllegalArgumentException.class, () -> Timing.of(List.of()));
    }

    static BenchmarkMeasurement measured(List<Double> without, List<Double> with, boolean used) {
        return new BenchmarkMeasurement(A, Timing.of(without), Timing.of(with), 100, 10, used, 8192, 20);
    }

    @Test
    void reductionAndSeparation() {
        BenchmarkMeasurement faster = measured(List.of(9.0, 10.0, 11.0), List.of(1.0, 2.0, 3.0), true);
        assertEquals(0.8, faster.measuredReduction(), 1e-9);
        assertTrue(faster.separated());
        BenchmarkMeasurement overlap = measured(List.of(1.0, 5.0, 9.0), List.of(2.0, 4.0, 8.0), true);
        assertFalse(overlap.separated());
        assertTrue(measured(List.of(1.0), List.of(2.0), true).measuredReduction() < 0);
    }

    private static Optional<CandidateEvaluation> predicted(double cost) {
        return Optional.of(new CandidateEvaluation(A, EvaluationStatus.EVALUATED, Optional.of(100.0),
                Optional.of(cost), Optional.of(8192L), true));
    }

    private static Recommendation e2(Optional<CandidateEvaluation> evaluation) {
        return new Recommendation(A, evaluation, EvidenceLevel.E2_HYPOTHETICAL, Confidence.MEDIUM, List.of());
    }

    @Test
    void directionOfPredictionAndMeasurement() {
        BenchmarkMeasurement faster = measured(List.of(10.0), List.of(1.0), true);
        BenchmarkMeasurement same = measured(List.of(10.0), List.of(9.9), true);
        BenchmarkMeasurement slower = measured(List.of(10.0), List.of(12.0), true);
        assertEquals(Optional.of(true), new BenchmarkResult(e2(predicted(10)), predicted(10), faster)
                .directionAgrees(0.02));
        assertEquals(Optional.of(false), new BenchmarkResult(e2(predicted(10)), predicted(10), slower)
                .directionAgrees(0.02));
        assertEquals(Optional.of(false), new BenchmarkResult(e2(predicted(10)), predicted(10), same)
                .directionAgrees(0.02));
        assertEquals(Optional.of(true), new BenchmarkResult(e2(predicted(99)), predicted(99), same)
                .directionAgrees(0.02));
        assertEquals(Optional.empty(), new BenchmarkResult(e2(predicted(10)), Optional.empty(), faster)
                .directionAgrees(0.02));
    }

    @Test
    void namedIndexDdl() {
        assertEquals("CREATE INDEX q ON s.t (a)", A.toDdl("s.t", "q"));
        assertEquals("CREATE INDEX ON t (a)", A.toDdl());
    }

    @Test
    void requestNeedsRuns() {
        AnalysisRequest analysis = new AnalysisRequest("1", "SELECT 1", List.of(), "p", 0, Optional.empty(),
                AnalysisOptions.DEFAULTS);
        assertThrows(IllegalArgumentException.class,
                () -> new BenchmarkRequest(analysis, "x", 0, 0, List.of(), BenchmarkRequest.DEFAULT_DEADLINE));
    }
}
