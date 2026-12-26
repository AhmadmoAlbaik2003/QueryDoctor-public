package com.querydoctor.model.plan;

import java.util.stream.Stream;

public record ExecutionPlan(String serverVersion, EvidenceKind evidenceKind, PlanNode root) {

    /** All nodes in depth-first order, each parent before its children (Listing 2.3). */
    public Stream<PlanNode> nodes() {
        return walk(root);
    }

    private static Stream<PlanNode> walk(PlanNode node) {
        return Stream.concat(Stream.of(node), node.children().stream().flatMap(ExecutionPlan::walk));
    }
}
