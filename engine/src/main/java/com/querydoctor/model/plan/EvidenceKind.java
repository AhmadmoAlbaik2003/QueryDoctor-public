package com.querydoctor.model.plan;

/** Where the numbers of a plan come from. */
public enum EvidenceKind {
    /** Plain EXPLAIN. */
    ESTIMATED,
    /** A saved EXPLAIN ANALYZE plan or a benchmark. */
    MEASURED
}
