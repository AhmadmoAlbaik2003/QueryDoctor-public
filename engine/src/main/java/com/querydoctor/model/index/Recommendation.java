package com.querydoctor.model.index;

import java.util.List;
import java.util.Optional;

public record Recommendation(
        IndexCandidate candidate,
        Optional<CandidateEvaluation> evaluation,
        EvidenceLevel evidenceLevel,
        Confidence confidence,
        List<String> warnings) {

    public Recommendation {
        warnings = List.copyOf(warnings);
        if (evaluation.isPresent() && !evaluation.get().candidate().equals(candidate)) {
            throw new IllegalArgumentException("the evaluation belongs to another candidate");
        }
        boolean tested = evaluation.isPresent()
                && evaluation.get().status() == EvaluationStatus.EVALUATED;
        if (evidenceLevel == EvidenceLevel.E2_HYPOTHETICAL && !tested) {
            throw new IllegalArgumentException("level E2 needs a finished what-if trial");
        }
    }

    /** How far to trust a recommendation (Section 3.7.5). Its warnings give the reasons. */
    public enum Confidence {
        /** Not tested, or tested with numbers that may be wrong or too small to matter. */
        LOW,
        /** The planner prefers the index, and nothing speaks against its estimates. */
        MEDIUM,
        /** Measured as a real index. */
        HIGH
    }
}
