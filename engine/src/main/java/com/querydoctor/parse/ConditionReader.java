package com.querydoctor.parse;

import static com.querydoctor.parse.SqlNodes.describe;
import static com.querydoctor.parse.SqlNodes.isColumn;
import static com.querydoctor.parse.SqlNodes.range;
import static com.querydoctor.parse.SqlNodes.requirePlain;
import static com.querydoctor.parse.SqlNodes.unsupported;

import com.querydoctor.model.query.ColumnRef;
import com.querydoctor.model.query.Predicate;
import com.querydoctor.model.query.Predicate.Kind;
import com.querydoctor.model.query.TextRange;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.ComparisonOperator;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;

/**
 * Turns the conditions of ON and WHERE into predicates. Only simple comparisons joined by AND are
 * supported.
 */
final class ConditionReader {

    private final TableScope scope;
    private final Constants constants;

    ConditionReader(TableScope scope, Constants constants) {
        this.scope = scope;
        this.constants = constants;
    }

    /** Splits a condition at its ANDs. A loop instead of recursion keeps long chains safe. */
    List<Predicate> read(Expression condition) throws UnsupportedSqlException {
        List<Predicate> predicates = new ArrayList<>();
        Deque<Expression> open = new ArrayDeque<>();
        open.push(condition);
        while (!open.isEmpty()) {
            Expression next = open.pop();
            if (next instanceof AndExpression and && !and.isUseOperator()) {
                open.push(and.getRightExpression());
                open.push(and.getLeftExpression());
            } else if (next instanceof ParenthesedExpressionList<?> list && list.size() == 1) {
                open.push(list.get(0));
            } else if (next instanceof ComparisonOperator comparison) {
                predicates.add(comparison(comparison));
            } else if (next instanceof Between between) {
                predicates.add(between(between));
            } else {
                throw unsupported("Only simple comparisons joined by AND are supported, "
                        + "but the condition has " + describe(next) + ".", next);
            }
        }
        return predicates;
    }

    private Predicate comparison(ComparisonOperator comparison) throws UnsupportedSqlException {
        Expression left = comparison.getLeftExpression();
        Expression right = comparison.getRightExpression();
        String operator = comparison.getStringExpression();
        requirePlain(comparison, left + " " + operator + " " + right);
        TextRange source = range(comparison).orElseThrow();

        if (isColumn(left) && isColumn(right)) {
            ColumnRef a = scope.resolve((Column) left);
            ColumnRef b = scope.resolve((Column) right);
            if (a.tableAlias().equals(b.tableAlias())) {
                throw unsupported("Comparing two columns of the same table is not supported.", comparison);
            }
            if (!operator.equals("=")) {
                throw unsupported("Tables can only be joined with =.", comparison);
            }
            return new Predicate(Kind.JOIN, a, operator, Optional.of(b), source);
        }
        if (isColumn(right)) {
            Expression value = left;
            left = right;
            right = value;
            operator = mirrored(operator);
        }
        if (!isColumn(left)) {
            throw unsupported("A comparison needs a plain column on one side, but it has "
                    + describe(left) + ".", comparison);
        }
        constants.require(right);
        Kind kind = switch (operator) {
            case "=" -> Kind.EQUALITY;
            case "<", "<=", ">", ">=" -> Kind.RANGE;
            case "<>", "!=" -> Kind.NOT_EQUAL;
            default -> throw unsupported("The operator of this comparison is not supported.", comparison);
        };
        return new Predicate(kind, scope.resolve((Column) left), operator, Optional.empty(), source);
    }

    private Predicate between(Between between) throws UnsupportedSqlException {
        Expression column = between.getLeftExpression();
        Expression start = between.getBetweenExpressionStart();
        Expression end = between.getBetweenExpressionEnd();
        if (!between.toString().equals(column + " BETWEEN " + start + " AND " + end)) {
            throw unsupported("NOT BETWEEN and BETWEEN SYMMETRIC are not supported.", column);
        }
        if (!isColumn(column)) {
            throw unsupported("BETWEEN needs a plain column, but it has " + describe(column) + ".", column);
        }
        constants.require(start);
        constants.require(end);
        // The parser records no position for BETWEEN itself, only for its parts.
        TextRange source = new TextRange(
                range(column).orElseThrow().start(), range(end).orElseThrow().end());
        return new Predicate(Kind.RANGE, scope.resolve((Column) column), "BETWEEN", Optional.empty(), source);
    }

    private static String mirrored(String operator) {
        return switch (operator) {
            case "<" -> ">";
            case "<=" -> ">=";
            case ">" -> "<";
            case ">=" -> "<=";
            default -> operator;
        };
    }
}
