package com.querydoctor.plan;

import com.querydoctor.model.plan.FindingSeverity;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.plan.PlanNode;
import com.querydoctor.model.query.SortKey;
import com.querydoctor.model.query.TextRange;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The plan observations of Table 3.7. To add a rule, write one more method and list it in
 * {@link #ALL}.
 */
final class PlanRules {

    static final List<PlanRule> ALL = List.of(
            PlanRules::seqScanSelectiveFilter,
            PlanRules::sortUnderLimit,
            PlanRules::nestedLoopManyLookups,
            PlanRules::rowEstimateGap,
            PlanRules::bitmapHeapScan);

    /** A filter that keeps at most this share of the table is selective. */
    private static final double SELECTIVE = 0.10;
    /** Scanning a smaller table is cheap anyway. */
    private static final long MIN_TABLE_ROWS = 10_000;
    /** Estimated and actual rows that differ by this factor are a large gap. */
    private static final double GAP_FACTOR = 5;
    /** Below this many rows, a wrong estimate does little harm. */
    private static final double GAP_MIN_ROWS = 100;

    private static final String NAME = "(?:[\\p{L}_][\\p{L}\\p{N}_$]*|\"(?:[^\"]|\"\")+\")";
    /** A sort key that is a plain column; the group holds the table alias, if there is one. */
    private static final Pattern COLUMN_KEY =
            Pattern.compile("(?:(" + NAME + ")\\.)?" + NAME + "(?: DESC)?(?: NULLS (?:FIRST|LAST))?");

    private PlanRules() {
    }

    static Optional<PlanFinding> seqScanSelectiveFilter(PlanNode node, PlanContext context) {
        if (!node.nodeType().equals("Seq Scan") || !node.filtered()) {
            return Optional.empty();
        }
        List<TextRange> conditions = context.indexableConditions(node);
        Optional<Long> tableRows = context.tableRows(node);
        if (conditions.isEmpty() || tableRows.isEmpty() || tableRows.get() < MIN_TABLE_ROWS) {
            return Optional.empty();
        }
        double rows = context.totalRows(node);
        if (rows > SELECTIVE * tableRows.get()) {
            return Optional.empty();
        }
        // With enough matches, the LIMIT ends the scan long before the end of the table.
        if (context.cutShort() && rows > context.features().limit().orElse(0L)) {
            return Optional.empty();
        }
        return finding("SeqScanSelectiveFilter", context, FindingSeverity.WARNING, conditions,
                "PostgreSQL reads all of " + name(node) + " (about " + count(tableRows.get())
                        + " rows) to keep about " + count(rows)
                        + ". An index on the filtered columns may avoid that, unless the estimate is wrong.");
    }

    /** Listing 3.1. */
    static Optional<PlanFinding> sortUnderLimit(PlanNode node, PlanContext context) {
        if (!node.nodeType().equals("Sort") || !context.parentType().equals("Limit") || node.isLeaf()) {
            return Optional.empty();
        }
        Optional<Long> limit = context.features().limit();
        if (limit.isEmpty() || !areColumnsOfOneTable(node.sortKeys())) {
            return Optional.empty();
        }
        double inputRows = context.totalRows(node.children().get(0));
        double large = Math.max(context.options().minRows(),
                (double) context.options().sortLimitFactor() * limit.get());
        if (inputRows < large) {
            return Optional.empty();
        }
        return finding("SortUnderLimit", context, FindingSeverity.WARNING,
                context.features().sortKeys().stream().map(SortKey::source).toList(),
                "About " + count(inputRows) + " rows are sorted by " + String.join(", ", node.sortKeys())
                        + " to return " + count(limit.get())
                        + ". An index in this order may avoid the sort.");
    }

    static Optional<PlanFinding> nestedLoopManyLookups(PlanNode node, PlanContext context) {
        if (!node.nodeType().equals("Nested Loop") || node.children().size() != 2) {
            return Optional.empty();
        }
        PlanNode inner = node.children().get(1);
        Optional<Double> measured = inner.actualLoops();
        if (measured.isEmpty() && context.cutShort()) {
            return Optional.empty(); // A LIMIT may stop the loop early, so the count is unknown.
        }
        double lookups = measured.orElseGet(
                () -> context.forChild(node, 0).totalRows(node.children().get(0)));
        PlanNode access = inner;
        while (access.relationName().isEmpty() && access.children().size() == 1) {
            access = access.children().get(0); // Skip Memoize and Materialize.
        }
        if (lookups < context.options().minRows() || access.alias().isEmpty()) {
            return Optional.empty();
        }
        boolean scan = access.nodeType().equals("Seq Scan");
        return finding("NestedLoopManyLookups", context,
                scan ? FindingSeverity.WARNING : FindingSeverity.INFO,
                context.joinConditions(access.alias().get()),
                "The join looks into " + name(access) + " about " + count(lookups) + " times"
                        + (scan ? " without an index. Check for an index on the join column."
                                : " through an index. Check that the row estimates are right."));
    }

    static Optional<PlanFinding> rowEstimateGap(PlanNode node, PlanContext context) {
        // The lowest step with a gap is the cause. Steps above it only pass the error on.
        if (!hasGap(node, context)) {
            return Optional.empty();
        }
        for (int i = 0; i < node.children().size(); i++) {
            if (hasGap(node.children().get(i), context.forChild(node, i))) {
                return Optional.empty();
            }
        }
        return finding("RowEstimateGap", context, FindingSeverity.WARNING, context.indexableConditions(node),
                "PostgreSQL expected about " + count(node.estimatedRows()) + " rows but got "
                        + count(node.actualRowsPerLoop().orElseThrow())
                        + ". Statistics may be old, or the filtered columns may depend on each other. "
                        + "Run ANALYZE before adding an index.");
    }

    private static boolean hasGap(PlanNode node, PlanContext context) {
        if (node.actualRowsPerLoop().isEmpty()) {
            return false;
        }
        double actual = node.actualRowsPerLoop().get();
        double estimated = node.estimatedRows();
        if (context.cutShort() && actual < estimated) {
            return false; // The step was stopped early, so it says nothing about the estimate.
        }
        double larger = Math.max(actual, estimated);
        double smaller = Math.max(1, Math.min(actual, estimated));
        return larger >= GAP_MIN_ROWS && larger >= GAP_FACTOR * smaller;
    }

    static Optional<PlanFinding> bitmapHeapScan(PlanNode node, PlanContext context) {
        if (!node.nodeType().equals("Bitmap Heap Scan") || node.isLeaf()) {
            return Optional.empty();
        }
        PlanNode bitmap = node.children().get(0);
        String reason;
        if (bitmap.nodeType().equals("BitmapAnd")) {
            reason = "combines several indexes";
        } else if (node.filtered()) {
            reason = "still has to filter the rows that the index finds";
        } else if (context.parentType().equals("Sort")) {
            reason = "returns the rows unsorted";
        } else {
            return Optional.empty();
        }
        double found = bitmap.children().stream().mapToDouble(PlanNode::estimatedRows)
                .max().orElse(bitmap.estimatedRows());
        if (found < context.options().minRows()) {
            return Optional.empty();
        }
        return finding("BitmapHeapScan", context, FindingSeverity.INFO, context.indexableConditions(node),
                "The bitmap scan of " + name(node) + " " + reason
                        + ". Check whether one multicolumn index can serve the filter and the order.");
    }

    private static boolean areColumnsOfOneTable(List<String> sortKeys) {
        Set<String> aliases = new HashSet<>();
        for (String key : sortKeys) {
            Matcher matcher = COLUMN_KEY.matcher(key);
            if (!matcher.matches()) {
                return false;
            }
            aliases.add(String.valueOf(matcher.group(1)));
        }
        return aliases.size() == 1;
    }

    private static Optional<PlanFinding> finding(String rule, PlanContext context,
            FindingSeverity severity, List<TextRange> sources, String evidence) {
        return Optional.of(new PlanFinding(rule, Optional.of(context.path()), evidence, severity, sources));
    }

    private static String name(PlanNode node) {
        return node.relationName().orElse("a table");
    }

    private static String count(double rows) {
        return String.format(Locale.ROOT, "%,d", Math.round(rows));
    }
}
