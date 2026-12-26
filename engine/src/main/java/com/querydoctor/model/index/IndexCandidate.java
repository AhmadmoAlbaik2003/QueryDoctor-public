package com.querydoctor.model.index;

import com.querydoctor.model.schema.IndexKey;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * A proposed index. Nothing in here says whether it was tested.
 *
 * @param relationName   SQL text of the table name, already quoted where needed
 * @param includeColumns SQL text of the INCLUDE columns; always empty in this version
 * @param predicate      condition of a partial index; always empty in this version
 * @param signature      canonical form; equal signatures mean equivalent candidates
 * @param rationale      why the candidate was generated
 */
public record IndexCandidate(
        long relationOid,
        String relationName,
        String accessMethod,
        List<IndexKey> keys,
        List<String> includeColumns,
        Optional<String> predicate,
        String signature,
        String rationale) {

    public IndexCandidate {
        keys = List.copyOf(keys);
        includeColumns = List.copyOf(includeColumns);
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("an index needs at least one key");
        }
    }

    /** The CREATE INDEX statement, without a final semicolon. Normal analysis never runs it. */
    public String toDdl() {
        return toDdl(relationName);
    }

    /** The same statement with another spelling of the table name, for example with its schema. */
    public String toDdl(String table) {
        return ddl("", table);
    }

    /** The same statement with a name for the index, already quoted where needed. */
    public String toDdl(String table, String indexName) {
        return ddl(indexName + " ", table);
    }

    private String ddl(String name, String table) {
        String using = accessMethod.equals("btree") ? "" : "USING " + accessMethod + " ";
        String include = includeColumns.isEmpty()
                ? "" : " INCLUDE (" + String.join(", ", includeColumns) + ")";
        String where = predicate.map(p -> " WHERE " + p).orElse("");
        return "CREATE INDEX " + name + "ON " + table + " " + using + keyList() + include + where;
    }

    /** The keys in brackets, for example {@code (customer_id, created_at DESC)}. */
    public String keyList() {
        return keys.stream().map(IndexKey::toSql).collect(Collectors.joining(", ", "(", ")"));
    }
}
