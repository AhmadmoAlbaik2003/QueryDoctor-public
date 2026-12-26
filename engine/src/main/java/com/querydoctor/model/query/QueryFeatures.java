package com.querydoctor.model.query;

import java.util.List;
import java.util.Optional;

/** Everything the rules need to know about the statement. */
public record QueryFeatures(
        List<TableRef> tables,
        List<Predicate> predicates,
        List<SortKey> sortKeys,
        List<ColumnRef> projections,
        Optional<Long> limit) {

    public QueryFeatures {
        tables = List.copyOf(tables);
        predicates = List.copyOf(predicates);
        sortKeys = List.copyOf(sortKeys);
        projections = List.copyOf(projections);
    }
}
