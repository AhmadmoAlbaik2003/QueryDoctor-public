package com.querydoctor.coordinator;

import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.query.TableRef;
import com.querydoctor.plan.ExecutionPlanParser;
import com.querydoctor.plan.PlanFormatException;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The plan that the user saved with EXPLAIN ANALYZE (FR-04).
 *
 * @param plan empty when the saved plan does not fit the statement or cannot be read
 * @param limitation what the user has to know about it
 */
record SavedPlan(Optional<ExecutionPlan> plan, String limitation) {

    static SavedPlan read(String json, QueryFeatures features) {
        try {
            ExecutionPlan plan = new ExecutionPlanParser().parse(json, "not recorded");
            Set<String> read = plan.nodes().flatMap(n -> n.relationName().stream()).collect(Collectors.toSet());
            if (read.equals(features.tables().stream().map(TableRef::name).collect(Collectors.toSet()))) {
                return new SavedPlan(Optional.of(plan),
                        "The findings come from the saved plan. The tests use the database as it is now.");
            }
            return unusable("It does not read the same tables as the statement.");
        } catch (PlanFormatException e) {
            return unusable(e.getMessage());
        }
    }

    private static SavedPlan unusable(String problem) {
        return new SavedPlan(Optional.empty(),
                "The saved plan was not used, and a new estimated plan took its place. " + problem);
    }
}
