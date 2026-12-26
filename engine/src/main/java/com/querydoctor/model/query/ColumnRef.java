package com.querydoctor.model.query;

/** A column, tied to one table of the query through that table's alias. */
public record ColumnRef(String tableAlias, String column) {

    /** Stands for all columns of the table, as in {@code SELECT o.*}. */
    public static final String ALL = "*";
}
