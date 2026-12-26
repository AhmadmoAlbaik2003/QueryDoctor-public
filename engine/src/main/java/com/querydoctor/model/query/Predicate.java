package com.querydoctor.model.query;

import java.util.Optional;

/**
 * One condition of the query. The compared value is left out on purpose: no rule
 * needs it, and SQL values must not spread into reports or logs.
 *
 * @param joinColumn the other side of a join condition, empty for the other kinds
 * @param source     where the condition stands in the SQL text
 */
public record Predicate(
        Kind kind,
        ColumnRef column,
        String operator,
        Optional<ColumnRef> joinColumn,
        TextRange source) {

    public enum Kind {
        EQUALITY,
        RANGE,
        /** Equality between columns of two tables. */
        JOIN,
        /** A filter that no B-tree key can serve. */
        NOT_EQUAL
    }

    public Predicate {
        if ((kind == Kind.JOIN) != joinColumn.isPresent()) {
            throw new IllegalArgumentException("exactly the join conditions have a join column");
        }
    }
}
