package com.querydoctor.plan;

import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.plan.PlanNode;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.schema.SchemaMetadata;
import java.util.ArrayList;
import java.util.List;

/** Walks the plan depth first (Listing 2.3) and applies every rule to every step. */
public final class PlanDiagnosisEngine {

    private final List<PlanRule> rules;

    public PlanDiagnosisEngine() {
        this(PlanRules.ALL);
    }

    PlanDiagnosisEngine(List<PlanRule> rules) {
        this.rules = List.copyOf(rules);
    }

    public List<PlanFinding> diagnose(ExecutionPlan plan, QueryFeatures features,
            SchemaMetadata metadata, AnalysisOptions options) {
        List<PlanFinding> findings = new ArrayList<>();
        visit(plan.root(), PlanContext.forRoot(plan.root(), features, metadata, options), findings);
        return findings;
    }

    /** The recursion is safe because the plan parser limits the depth. */
    private void visit(PlanNode node, PlanContext context, List<PlanFinding> findings) {
        for (PlanRule rule : rules) {
            rule.check(node, context).ifPresent(findings::add);
        }
        for (int i = 0; i < node.children().size(); i++) {
            visit(node.children().get(i), context.forChild(node, i), findings);
        }
    }
}
