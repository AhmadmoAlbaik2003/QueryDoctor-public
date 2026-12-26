package com.querydoctor.model.schema;

import java.util.List;
import java.util.Optional;

/**
 * A table in the catalog.
 *
 * @param estimatedRows   empty when the table was never analyzed
 * @param staleStatistics many rows changed since the table was last analyzed
 */
public record TableMetadata(
        long oid,
        String schema,
        String name,
        Optional<Long> estimatedRows,
        boolean staleStatistics,
        List<ColumnMetadata> columns) {

    public TableMetadata {
        columns = List.copyOf(columns);
    }
}
