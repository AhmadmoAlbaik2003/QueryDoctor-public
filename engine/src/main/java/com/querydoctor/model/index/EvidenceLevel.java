package com.querydoctor.model.index;

/** How strongly a recommendation is supported (Section 3.7.1). */
public enum EvidenceLevel {
    /** Rule-based suggestion only. */
    E1_HEURISTIC,
    /** Tested with a hypothetical index. */
    E2_HYPOTHETICAL,
    /** Measured as a real index on a benchmark database. */
    E3_BENCHMARKED
}
