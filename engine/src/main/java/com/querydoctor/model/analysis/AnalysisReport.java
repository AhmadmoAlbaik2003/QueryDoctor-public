package com.querydoctor.model.analysis;

import com.querydoctor.model.index.DroppedCandidate;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.schema.DatabaseInfo;
import java.util.List;
import java.util.Optional;

/**
 * The answer to one request.
 *
 * @param problem     why the analysis stopped early, empty when it did not
 * @param database    empty when there was no connection
 * @param baseline    the plan behind the findings, empty when none could be read
 * @param dropped     every candidate that is not recommended, with the reason
 * @param limitations what was not covered or measured
 */
public record AnalysisReport(
        AnalysisRequest request,
        AnalysisStatus status,
        Optional<AnalysisProblem> problem,
        Optional<DatabaseInfo> database,
        Optional<ExecutionPlan> baseline,
        List<PlanFinding> findings,
        List<Recommendation> recommendations,
        List<DroppedCandidate> dropped,
        List<String> limitations,
        RunMetrics metrics) {

    public AnalysisReport {
        findings = List.copyOf(findings);
        recommendations = List.copyOf(recommendations);
        dropped = List.copyOf(dropped);
        limitations = List.copyOf(limitations);
    }
}
