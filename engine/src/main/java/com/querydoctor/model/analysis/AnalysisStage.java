package com.querydoctor.model.analysis;

/**
 * The steps of one analysis, in order. Used for progress messages and stage times. They are the
 * ten numbered stages of Figure 3.8, and CONNECT for the Session Manager.
 */
public enum AnalysisStage {
    /** 1: Feature Extractor, with the SQL Parser. */
    VALIDATE,
    /** 2: Static Analyzer. */
    CHECK_SQL_RULES,
    CONNECT,
    /** 3: Metadata Reader. */
    READ_CATALOG,
    /** 4: Plan Reader. */
    READ_PLAN,
    /** 5: Plan Analyzer. */
    DIAGNOSE,
    /** 6: Candidate Generator. */
    GENERATE_CANDIDATES,
    /** 7: Candidate Pruner. */
    PRUNE_CANDIDATES,
    /** 8: HypoPG Evaluator. */
    TEST_CANDIDATES,
    /** 9: Ranker. */
    RANK,
    /** 10: Report Builder. */
    REPORT
}
