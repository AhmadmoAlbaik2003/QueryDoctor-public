package com.querydoctor.parse;

import static com.querydoctor.parse.SqlNodes.describe;
import static com.querydoctor.parse.SqlNodes.isBooleanWord;
import static com.querydoctor.parse.SqlNodes.unsupported;

import java.util.Locale;
import java.util.Set;
import net.sf.jsqlparser.expression.BooleanValue;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.DateTimeLiteralExpression;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.JdbcParameter;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.SignedExpression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.schema.Column;

/**
 * Decides which values a column may be compared with: a literal, a signed number, a cast constant or
 * a placeholder that has a sample value.
 */
final class Constants {

    /** Built-in types that a literal may be cast to. A user-defined type could run user code. */
    static final Set<String> CAST_TYPES = Set.of(
            "smallint", "int2", "integer", "int", "int4", "bigint", "int8", "numeric", "decimal",
            "real", "float4", "double precision", "float8", "boolean", "bool", "uuid",
            "text", "varchar", "character varying", "char", "character",
            "date", "time", "timestamp", "timestamptz",
            "timestamp with time zone", "timestamp without time zone");

    private final int parameterCount;

    /** @param parameterCount number of sample values supplied for $1, $2, ... */
    Constants(int parameterCount) {
        this.parameterCount = parameterCount;
    }

    /** Rejects everything that is not such a constant. */
    void require(Expression value) throws UnsupportedSqlException {
        switch (value) {
            case LongValue v -> { }
            case DoubleValue v -> { }
            case BooleanValue v -> { }
            case DateTimeLiteralExpression v -> { }
            case Column c when isBooleanWord(c) -> { }
            case StringValue s when s.getPrefix() == null -> { }
            case SignedExpression s when s.getExpression() instanceof LongValue
                    || s.getExpression() instanceof DoubleValue -> { }
            case CastExpression c -> {
                String type = c.getColDataType() == null ? "" : c.getColDataType().getDataType();
                // The length or precision, as in varchar(10), does not matter here.
                type = type.toLowerCase(Locale.ROOT).replaceFirst("\\s*\\([\\d, ]*\\)", "");
                if (!CAST_TYPES.contains(type)) {
                    throw unsupported("This cast is not supported. Only common built-in types are.", c);
                }
                require(c.getLeftExpression());
            }
            case JdbcParameter p -> requireSample(p);
            case NullValue n -> throw unsupported(
                    "A comparison with NULL is never true, and IS NULL is not supported.", n);
            default -> throw unsupported("A column can only be compared with a constant, "
                    + "but the condition has " + describe(value) + ".", value);
        }
    }

    private void requireSample(JdbcParameter parameter) throws UnsupportedSqlException {
        if (!parameter.toString().matches("\\$[1-9]\\d{0,4}")) {
            throw unsupported("Write placeholders as $1, $2 and so on.", parameter);
        }
        if (parameter.getIndex() > parameterCount) {
            throw unsupported("The placeholder " + parameter + " has no sample value.", parameter);
        }
    }
}
