package com.querydoctor.model.plan;

import java.util.List;
import java.util.Optional;

/**
 * One step of an execution plan. The text of its conditions is left out, because it repeats
 * the values of the SQL.
 *
 * @param alias             name of the table inside the query
 * @param estimatedRows     rows of one execution; in a parallel part of the plan, of one worker
 * @param actualRowsPerLoop empty when the plan was not measured or the step never ran
 * @param actualLoops       how often the step ran, empty when the plan was not measured
 * @param filtered          rows are read first and then dropped by a filter
 * @param workersPlanned    parallel workers below a Gather or Gather Merge, otherwise 0
 * @param sortKeys          keys as PostgreSQL prints them, for example {@code created_at DESC}
 */
public record PlanNode(
        String nodeType,
        Optional<String> relationName,
        Optional<String> alias,
        Optional<String> indexName,
        double startupCost,
        double totalCost,
        double estimatedRows,
        Optional<Double> actualRowsPerLoop,
        Optional<Double> actualLoops,
        boolean filtered,
        boolean parallelAware,
        int workersPlanned,
        List<String> sortKeys,
        List<PlanNode> children) {

    public PlanNode {
        sortKeys = List.copyOf(sortKeys);
        children = List.copyOf(children);
    }

    public boolean isLeaf() {
        return children.isEmpty();
    }
}
