package com.querydoctor.model.schema;

import java.util.List;
import java.util.Optional;

/**
 * An existing index.
 *
 * @param predicate the WHERE condition of a partial index
 * @param valid     false when the planner cannot use the index, for example after
 *                  a failed CREATE INDEX CONCURRENTLY
 */
public record IndexMetadata(
        String name,
        long tableOid,
        String accessMethod,
        List<IndexKey> keys,
        List<String> includeColumns,
        Optional<String> predicate,
        boolean valid) {

    public IndexMetadata {
        keys = List.copyOf(keys);
        includeColumns = List.copyOf(includeColumns);
    }
}
