package com.querydoctor.plan;

import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.plan.PlanNode;
import com.querydoctor.model.query.Predicate;
import com.querydoctor.model.query.Predicate.Kind;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.query.TextRange;
import com.querydoctor.model.schema.SchemaMetadata;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * What a rule knows about a step besides the step itself.
 *
 * @param path       unique position in the plan, for example {@code Limit/Sort}
 * @param parentType type of the step above; Gather and Gather Merge are skipped, because they
 *                   only collect the rows of parallel workers
 * @param workers    planned workers of the Gather above, or 0 outside a parallel part
 * @param cutShort   a LIMIT may stop this step before it has returned all its rows
 */
record PlanContext(
        String path,
        String parentType,
        int workers,
        boolean cutShort,
        QueryFeatures features,
        SchemaMetadata metadata,
        AnalysisOptions options) {

    private static final Set<String> JOINS = Set.of("Nested Loop", "Hash Join", "Merge Join");

    /** Steps that read all their input before they return the first row. */
    private static final Set<String> BLOCKING =
            Set.of("Sort", "Hash", "Aggregate", "Bitmap Heap Scan", "BitmapAnd", "BitmapOr");

    static PlanContext forRoot(PlanNode root, QueryFeatures features, SchemaMetadata metadata,
            AnalysisOptions options) {
        return new PlanContext(root.nodeType(), "", 0, false, features, metadata, options);
    }

    PlanContext forChild(PlanNode node, int position) {
        PlanNode child = node.children().get(position);
        boolean gather = node.nodeType().startsWith("Gather");
        boolean innerSide = position > 0 && JOINS.contains(node.nodeType());

        int childWorkers = gather ? node.workersPlanned() : workers;
        if (innerSide && !child.parallelAware()) {
            childWorkers = 0; // Every worker reads the whole inner side on its own.
        }
        boolean childCutShort = switch (node.nodeType()) {
            case "Limit" -> true;
            case "Merge Join" -> true; // It stops as soon as one side has no more rows.
            default -> cutShort && !BLOCKING.contains(node.nodeType());
        };
        String childPath = path + "/" + child.nodeType() + (node.children().size() > 1 ? "[" + position + "]" : "");
        return new PlanContext(childPath, gather ? parentType : node.nodeType(),
                childWorkers, childCutShort, features, metadata, options);
    }

    /**
     * Estimated rows over all workers. PostgreSQL divides the rows of a parallel step by the
     * number of workers plus the share of work that the leader is expected to do.
     */
    double totalRows(PlanNode node) {
        double leader = Math.max(0, 1 - 0.3 * workers);
        return node.estimatedRows() * (workers == 0 ? 1 : workers + leader);
    }

    /** Rows of the table that a scan reads, empty when the catalog does not know. */
    Optional<Long> tableRows(PlanNode scan) {
        return features.tables().stream()
                .filter(table -> scan.alias().equals(Optional.of(table.alias())))
                .findFirst()
                .flatMap(metadata::find)
                .flatMap(table -> table.estimatedRows());
    }

    /** Places in the SQL of the conditions on one table that a B-tree index could serve. */
    List<TextRange> indexableConditions(PlanNode scan) {
        return features.predicates().stream()
                .filter(p -> p.kind() == Kind.EQUALITY || p.kind() == Kind.RANGE)
                .filter(p -> scan.alias().equals(Optional.of(p.column().tableAlias())))
                .map(Predicate::source)
                .toList();
    }

    /** Places in the SQL of the join conditions on one table. */
    List<TextRange> joinConditions(String alias) {
        return features.predicates().stream()
                .filter(p -> p.kind() == Kind.JOIN)
                .filter(p -> p.column().tableAlias().equals(alias)
                        || p.joinColumn().orElseThrow().tableAlias().equals(alias))
                .map(Predicate::source)
                .toList();
    }
}
