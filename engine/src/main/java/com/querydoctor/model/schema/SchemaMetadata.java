package com.querydoctor.model.schema;

import com.querydoctor.model.query.TableRef;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The catalog data of the tables that the query uses.
 *
 * @param oidByAlias the table behind each alias, as PostgreSQL resolved it; may be empty
 */
public record SchemaMetadata(List<TableMetadata> tables, List<IndexMetadata> indexes, Map<String, Long> oidByAlias) {

    public SchemaMetadata {
        tables = List.copyOf(tables);
        indexes = List.copyOf(indexes);
        oidByAlias = Map.copyOf(oidByAlias);
    }

    /** Finds tables by name only, which is enough when no two schemas have a table of the same name. */
    public SchemaMetadata(List<TableMetadata> tables, List<IndexMetadata> indexes) {
        this(tables, indexes, Map.of());
    }

    /** The table behind a name in the query, empty when it is unknown or not unique. */
    public Optional<TableMetadata> find(TableRef ref) {
        Long oid = oidByAlias.get(ref.alias());
        if (oid != null) {
            return tables.stream().filter(t -> t.oid() == oid).findFirst();
        }
        List<TableMetadata> matches = tables.stream()
                .filter(t -> t.name().equals(ref.name()))
                .filter(t -> ref.schema().isEmpty() || ref.schema().get().equals(t.schema()))
                .toList();
        return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
    }
}
