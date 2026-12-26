package com.querydoctor.model.schema;

import com.querydoctor.model.query.SqlIdentifiers;

/**
 * One key of an index.
 *
 * @param expression SQL text, already quoted where needed
 * @param opclass    SQL text of a special collation or operator class, empty for the default ones
 */
public record IndexKey(String expression, String opclass, boolean descending, boolean nullsFirst) {

    /** A plain column with all default options. */
    public static IndexKey column(String name, boolean descending) {
        return new IndexKey(SqlIdentifiers.quote(name), "", descending, descending);
    }

    /** True when the key sorts like a plain ORDER BY on the same expression. */
    public boolean hasDefaultOptions() {
        return opclass.isEmpty() && nullsFirst == descending;
    }

    public String toSql() {
        return expression + (opclass.isEmpty() ? "" : " " + opclass) + (descending ? " DESC" : "")
                + (nullsFirst == descending ? "" : nullsFirst ? " NULLS FIRST" : " NULLS LAST");
    }
}
