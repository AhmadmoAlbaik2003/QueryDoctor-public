package com.querydoctor.coordinator;

import com.querydoctor.model.benchmark.BenchmarkMeasurement;
import com.querydoctor.model.benchmark.BenchmarkResult;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.index.EvidenceLevel;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.model.index.Recommendation.Confidence;
import com.querydoctor.rank.RecommendationExplainer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Judges what a measurement says about a recommendation. */
final class BenchmarkConfidence {

    /** With fewer runs, the middle halves can be apart by chance. */
    private static final int MIN_RUNS = 5;

    private BenchmarkConfidence() {
    }

    /** Level E3. Confidence HIGH needs enough runs and a gain larger than ε whose middle half does not overlap. */
    static BenchmarkResult result(Recommendation recommendation, BenchmarkMeasurement measurement, double noise) {
        Optional<CandidateEvaluation> predicted =
                recommendation.evaluation().filter(e -> e.status() == EvaluationStatus.EVALUATED);
        List<String> warnings = new ArrayList<>(recommendation.warnings());
        warnings.removeAll(RecommendationExplainer.ANSWERED_BY_A_MEASUREMENT);
        double change = measurement.measuredReduction();
        Confidence confidence;
        if (!measurement.indexUsed()) {
            confidence = Confidence.LOW;
            warnings.add("PostgreSQL did not use the real index for this statement.");
        } else if (change < -noise) {
            confidence = Confidence.LOW;
            warnings.add("The statement was slower with the index.");
        } else if (change <= noise) {
            confidence = Confidence.LOW;
            warnings.add("The index made no measurable difference.");
        } else if (measurement.without().runs() < MIN_RUNS) {
            confidence = Confidence.MEDIUM;
            warnings.add("Only " + measurement.without().runs() + " timed runs per state. At least " + MIN_RUNS
                    + " are needed for a high confidence.");
        } else if (measurement.separated()) {
            confidence = Confidence.HIGH;
        } else {
            confidence = Confidence.MEDIUM;
            warnings.add("The run times with and without the index overlap, so the gain is uncertain.");
        }
        warnings.add("Measured on the benchmark database. Times on other servers and data differ.");
        Recommendation measured = new Recommendation(recommendation.candidate(), recommendation.evaluation(),
                EvidenceLevel.E3_BENCHMARKED, confidence, warnings);
        return new BenchmarkResult(measured, predicted, measurement);
    }
}
