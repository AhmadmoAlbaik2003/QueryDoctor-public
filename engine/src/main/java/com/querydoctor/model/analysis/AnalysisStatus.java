package com.querydoctor.model.analysis;

/** The one final status of a request (Section 3.5.1, Figure 3.12). */
public enum AnalysisStatus {
    COMPLETED,
    /** An early stage gave valid evidence but a later stage could not run. */
    PARTIAL,
    /** The input is outside the supported subset. This is not an engine fault. */
    UNSUPPORTED,
    FAILED,
    CANCELLED
}
