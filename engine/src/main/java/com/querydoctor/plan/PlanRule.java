package com.querydoctor.plan;

import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.plan.PlanNode;
import java.util.Optional;

/** One diagnostic rule. It looks at a single plan step and stays silent (empty) when in doubt. */
interface PlanRule {

    Optional<PlanFinding> check(PlanNode node, PlanContext context);
}
