package com.querydoctor.model.index;

import java.util.Optional;
import java.util.OptionalDouble;

/** The result of one what-if trial. A missing number stays empty and is never stored as zero. */
public record CandidateEvaluation(
        IndexCandidate candidate,
        EvaluationStatus status,
        Optional<Double> baselineRootCost,
        Optional<Double> candidateRootCost,
        Optional<Long> estimatedSizeBytes,
        boolean candidateUsedInPlan) {

    public CandidateEvaluation {
        if (status == EvaluationStatus.EVALUATED
                && (baselineRootCost.isEmpty() || candidateRootCost.isEmpty())) {
            throw new IllegalArgumentException("an evaluated candidate needs both root costs");
        }
    }

    /** A candidate without a trial result, for example because HypoPG is missing. */
    public static CandidateEvaluation notEvaluated(IndexCandidate candidate, EvaluationStatus status) {
        return new CandidateEvaluation(
                candidate, status, Optional.empty(), Optional.empty(), Optional.empty(), false);
    }

    /**
     * Relative cost reduction (C0 - C1) / C0 of Equation 2.5, so 0.98 means 98% cheaper.
     * Empty when there was no valid trial, and 0 when the planner ignored the index.
     */
    public OptionalDouble reduction() {
        if (status != EvaluationStatus.EVALUATED || baselineRootCost.get() <= 0) {
            return OptionalDouble.empty();
        }
        if (!candidateUsedInPlan) {
            return OptionalDouble.of(0);
        }
        double baseline = baselineRootCost.get();
        return OptionalDouble.of((baseline - candidateRootCost.get()) / baseline);
    }
}
