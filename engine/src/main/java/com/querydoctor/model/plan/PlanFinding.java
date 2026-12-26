package com.querydoctor.model.plan;

import com.querydoctor.model.query.TextRange;
import java.util.List;
import java.util.Optional;

/**
 * A problem that one rule found.
 *
 * @param nodePath the plan step it refers to, empty for a rule on the SQL alone
 * @param evidence what was seen and what it may mean, in words for the user
 * @param sources  the parts of the SQL behind it; empty means the whole statement
 */
public record PlanFinding(
        String ruleId,
        Optional<String> nodePath,
        String evidence,
        FindingSeverity severity,
        List<TextRange> sources) {

    public PlanFinding {
        sources = List.copyOf(sources);
    }
}
