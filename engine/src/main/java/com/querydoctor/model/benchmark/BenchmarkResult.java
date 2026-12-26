package com.querydoctor.model.benchmark;

import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.Recommendation;
import java.util.Optional;

/**
 * A recommendation at level E3, with the measurement behind it.
 *
 * @param predicted the HypoPG trial on the same database, empty when there was none
 */
public record BenchmarkResult(
        Recommendation recommendation, Optional<CandidateEvaluation> predicted, BenchmarkMeasurement measurement) {

    /**
     * For RQ3: whether the predicted cost change and the measured time change point the same way.
     * A change within ε either way counts as no change. Empty without a prediction.
     */
    public Optional<Boolean> directionAgrees(double noiseThreshold) {
        return predicted.flatMap(p -> p.reduction().isPresent() ? Optional.of(p.reduction().getAsDouble())
                        : Optional.empty())
                .map(reduction -> direction(reduction, noiseThreshold)
                        == direction(measurement.measuredReduction(), noiseThreshold));
    }

    static int direction(double reduction, double noiseThreshold) {
        return Math.abs(reduction) <= noiseThreshold ? 0 : reduction > 0 ? 1 : -1;
    }
}
