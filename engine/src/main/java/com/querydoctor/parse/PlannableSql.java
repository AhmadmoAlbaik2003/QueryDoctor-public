package com.querydoctor.parse;

import com.querydoctor.model.query.TypedParameter;
import java.util.List;
import java.util.Locale;
import net.sf.jsqlparser.expression.JdbcParameter;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.util.deparser.ExpressionDeParser;
import net.sf.jsqlparser.util.deparser.SelectDeParser;

/** Writes the text that PostgreSQL plans. It comes from the checked statement, never from the input. */
final class PlannableSql {

    private PlannableSql() {
    }

    /**
     * Replaces each placeholder with its sample value as a typed constant, so the result is the
     * plan for exactly that value (Section 3.4.2). A text value stays a plain literal, which takes
     * the type of the column, as a placeholder does. A cast to text would fail on an enum column
     * and keep the planner from using an index on a char(n) column.
     */
    static String of(PlainSelect select, List<TypedParameter> parameters) throws UnsupportedSqlException {
        for (TypedParameter parameter : parameters) {
            check(parameter);
        }
        if (parameters.isEmpty()) {
            return select.toString();
        }
        StringBuilder sql = new StringBuilder();
        ExpressionDeParser expressions = new ExpressionDeParser() {
            @Override
            public <S> StringBuilder visit(JdbcParameter placeholder, S context) {
                TypedParameter sample = parameters.get(placeholder.getIndex() - 1);
                String literal = "'" + sample.value().replace("'", "''") + "'";
                return sample.type().equalsIgnoreCase("text") ? sql.append(literal)
                        : sql.append("CAST(").append(literal).append(" AS ").append(sample.type()).append(')');
            }
        };
        SelectDeParser statement = new SelectDeParser(expressions, sql);
        expressions.setSelectVisitor(statement);
        expressions.setBuilder(sql);
        statement.visit(select, null);
        return sql.toString();
    }

    private static void check(TypedParameter parameter) throws UnsupportedSqlException {
        if (parameter.value() == null) {
            throw new UnsupportedSqlException("Every placeholder needs a sample value that is not NULL.");
        }
        if (parameter.value().indexOf('\0') >= 0) {
            throw new UnsupportedSqlException("A sample value may not contain a zero character.");
        }
        // The type becomes part of the SQL text, so only names from the fixed list may pass.
        if (!Constants.CAST_TYPES.contains(parameter.type().toLowerCase(Locale.ROOT))) {
            throw new UnsupportedSqlException(
                    "The type of a sample value is not supported. Only common built-in types are.");
        }
    }
}
