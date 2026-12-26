package com.querydoctor.model.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.model.index.Recommendation.Confidence;
import com.querydoctor.model.schema.IndexKey;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CandidateEvaluationTest {

    private static final IndexCandidate A = candidate("a");

    private static IndexCandidate candidate(String column) {
        return new IndexCandidate(1, "t", "btree", List.of(IndexKey.column(column, false)),
                List.of(), Optional.empty(), column, "");
    }

    private static CandidateEvaluation trial(double baseline, double cost, boolean used) {
        return new CandidateEvaluation(A, EvaluationStatus.EVALUATED,
                Optional.of(baseline), Optional.of(cost), Optional.empty(), used);
    }

    @Test
    void reductionMatchesTable310() {
        assertEquals(0.982, trial(18_500, 330, true).reduction().getAsDouble(), 0.0005);
        assertEquals(0.922, trial(18_500, 1_450, true).reduction().getAsDouble(), 0.0005);
        assertEquals(0.843, trial(18_500, 2_900, true).reduction().getAsDouble(), 0.0005);
    }

    @Test
    void anIgnoredCandidateGetsNoCredit() {
        assertEquals(OptionalDouble.of(0), trial(100, 50, false).reduction());
    }

    @Test
    void aZeroBaselineGivesNoReduction() {
        assertTrue(trial(0, 0, true).reduction().isEmpty());
    }

    @ParameterizedTest
    @EnumSource(value = EvaluationStatus.class, mode = EnumSource.Mode.EXCLUDE, names = "EVALUATED")
    void withoutATrialNothingIsZero(EvaluationStatus status) {
        CandidateEvaluation evaluation = CandidateEvaluation.notEvaluated(A, status);

        assertTrue(evaluation.candidateRootCost().isEmpty());
        assertTrue(evaluation.reduction().isEmpty());
    }

    @Test
    void evaluatedWithoutACostIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new CandidateEvaluation(A,
                EvaluationStatus.EVALUATED, Optional.of(1.0), Optional.empty(), Optional.empty(), true));
    }

    @Test
    void levelE2NeedsAFinishedTrial() {
        Optional<CandidateEvaluation> untested =
                Optional.of(CandidateEvaluation.notEvaluated(A, EvaluationStatus.UNAVAILABLE));

        new Recommendation(A, untested, EvidenceLevel.E1_HEURISTIC, Confidence.LOW, List.of());
        new Recommendation(A, Optional.of(trial(2, 1, true)), EvidenceLevel.E2_HYPOTHETICAL, Confidence.MEDIUM, List.of());
        assertThrows(IllegalArgumentException.class,
                () -> new Recommendation(A, untested, EvidenceLevel.E2_HYPOTHETICAL, Confidence.MEDIUM, List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new Recommendation(A, Optional.empty(), EvidenceLevel.E2_HYPOTHETICAL, Confidence.MEDIUM, List.of()));
    }

    @Test
    void anEvaluationCannotSupportAnotherCandidate() {
        assertThrows(IllegalArgumentException.class, () -> new Recommendation(candidate("b"),
                Optional.of(trial(2, 1, true)), EvidenceLevel.E2_HYPOTHETICAL, Confidence.MEDIUM, List.of()));
    }
}
