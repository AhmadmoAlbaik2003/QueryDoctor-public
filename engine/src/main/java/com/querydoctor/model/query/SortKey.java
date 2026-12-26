package com.querydoctor.model.query;

/** One ORDER BY key. */
public record SortKey(ColumnRef column, boolean descending, boolean nullsFirst, TextRange source) {

    /** PostgreSQL puts nulls last for ASC and first for DESC unless told otherwise. */
    public boolean hasDefaultNullOrder() {
        return nullsFirst == descending;
    }
}
