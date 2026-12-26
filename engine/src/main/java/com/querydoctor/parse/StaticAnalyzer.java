package com.querydoctor.parse;

import com.querydoctor.model.plan.FindingSeverity;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.query.Predicate;
import com.querydoctor.model.query.Predicate.Kind;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.query.TableRef;
import com.querydoctor.model.query.TextRange;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Rules on the SQL alone. They also work when there is no database connection. */
public final class StaticAnalyzer {

    public List<PlanFinding> check(QueryFeatures features) {
        List<PlanFinding> findings = new ArrayList<>();
        limitWithoutOrder(features, findings);
        unjoinedTable(features, findings);
        notEqualCondition(features, findings);
        return findings;
    }

    private static void limitWithoutOrder(QueryFeatures features, List<PlanFinding> findings) {
        if (features.limit().isPresent() && features.sortKeys().isEmpty()) {
            findings.add(finding("LimitWithoutOrder", FindingSeverity.WARNING, List.of(),
                    "LIMIT without ORDER BY may return different rows on each run."));
        }
    }

    private static void unjoinedTable(QueryFeatures features, List<PlanFinding> findings) {
        List<String> aliases = features.tables().stream().map(TableRef::alias).toList();
        List<Predicate> joins = features.predicates().stream().filter(p -> p.kind() == Kind.JOIN).toList();
        Set<String> reached = new HashSet<>(Set.of(aliases.get(0)));
        boolean grew = true;
        while (grew) {
            grew = false;
            for (Predicate join : joins) {
                String a = join.column().tableAlias();
                String b = join.joinColumn().orElseThrow().tableAlias();
                if (reached.contains(a) != reached.contains(b)) {
                    reached.addAll(List.of(a, b));
                    grew = true;
                }
            }
        }
        List<String> missing = aliases.stream().filter(alias -> !reached.contains(alias)).toList();
        if (!missing.isEmpty()) {
            findings.add(finding("UnjoinedTable", FindingSeverity.WARNING, List.of(),
                    "No join condition connects " + String.join(", ", missing) + " to " + aliases.get(0)
                            + ", so their rows are combined in every possible way."));
        }
    }

    private static void notEqualCondition(QueryFeatures features, List<PlanFinding> findings) {
        for (Predicate predicate : features.predicates()) {
            if (predicate.kind() == Kind.NOT_EQUAL) {
                findings.add(finding("NotEqualCondition", FindingSeverity.INFO, List.of(predicate.source()),
                        "A B-tree index cannot search for " + predicate.column().column()
                                + " <> value, so this condition suggests no index."));
            }
        }
    }

    private static PlanFinding finding(
            String rule, FindingSeverity severity, List<TextRange> sources, String evidence) {
        return new PlanFinding(rule, Optional.empty(), evidence, severity, sources);
    }
}
