package com.querydoctor.model.index;

import java.util.Optional;

/**
 * A candidate that is not recommended, and why (FR-06).
 *
 * @param evaluation the trial result, or that the budget left no trial for it; empty when it was dropped
 *                   before the trials were planned
 */
public record DroppedCandidate(
        IndexCandidate candidate, Reason reason, String detail, Optional<CandidateEvaluation> evaluation) {

    public enum Reason {
        /** Another candidate works the same for this query. */
        DUPLICATE,
        /** An existing index already does this job. */
        ALREADY_COVERED,
        /** The beam was full of better candidates. */
        SEARCH_LIMIT,
        /** The planner-call budget P was used up. */
        BUDGET,
        /** A column is unknown or cannot be a B-tree key. */
        UNSUPPORTED_COLUMN,
        /** Tested, but the planner ignored it or the gain is within the noise. */
        NO_SHOWN_BENEFIT,
        /** Tested, but another candidate gains clearly more and is not larger. */
        DOMINATED
    }

    /** The search stopped before this candidate, so nobody knows whether it would help. */
    public boolean leftUntested() {
        return reason == Reason.BUDGET || reason == Reason.SEARCH_LIMIT;
    }

    /** A candidate that was dropped before the trials were planned. */
    public DroppedCandidate(IndexCandidate candidate, Reason reason, String detail) {
        this(candidate, reason, detail, Optional.empty());
    }
}
