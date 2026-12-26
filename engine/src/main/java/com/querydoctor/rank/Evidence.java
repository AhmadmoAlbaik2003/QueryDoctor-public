package com.querydoctor.rank;

import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.DroppedCandidate;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.schema.DatabaseInfo;
import com.querydoctor.model.schema.SchemaMetadata;
import java.util.List;
import java.util.Optional;

/**
 * What the stages found, handed to the {@link RecommendationExplainer}. When a request ends early,
 * the parts that were not reached are empty.
 *
 * @param ranked      best candidate first
 * @param limitations what a stage could not do, in words for the user
 */
public record Evidence(
        Optional<DatabaseInfo> database,
        Optional<SchemaMetadata> metadata,
        Optional<ExecutionPlan> baseline,
        List<PlanFinding> findings,
        List<CandidateEvaluation> ranked,
        List<DroppedCandidate> dropped,
        List<String> limitations) {

    public Evidence {
        findings = List.copyOf(findings);
        ranked = List.copyOf(ranked);
        dropped = List.copyOf(dropped);
        limitations = List.copyOf(limitations);
    }

    /** For a request without results. */
    public static Evidence none(Optional<DatabaseInfo> database) {
        return new Evidence(database, Optional.empty(), Optional.empty(), List.of(), List.of(), List.of(), List.of());
    }
}
