package com.querydoctor.model.analysis;

import com.querydoctor.model.query.TypedParameter;
import java.util.List;
import java.util.Optional;

public record AnalysisRequest(
        String requestId,
        String sql,
        List<TypedParameter> parameters,
        String profileId,
        int documentVersion,
        Optional<String> savedPlan,
        AnalysisOptions options) {

    public AnalysisRequest {
        parameters = List.copyOf(parameters);
    }

    /** Leaves the SQL and the saved plan out, because they must never reach a log (NFR-02). */
    @Override
    public String toString() {
        return "AnalysisRequest[requestId=" + requestId
                + ", documentVersion=" + documentVersion + "]";
    }
}
