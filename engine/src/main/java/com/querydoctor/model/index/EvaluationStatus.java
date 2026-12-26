package com.querydoctor.model.index;

/** What happened when a candidate was due to be evaluated. */
public enum EvaluationStatus {
    EVALUATED,
    /** HypoPG is not available. */
    UNAVAILABLE,
    FAILED,
    /** Cut by the planner-call budget P. */
    SKIPPED_BUDGET
}
