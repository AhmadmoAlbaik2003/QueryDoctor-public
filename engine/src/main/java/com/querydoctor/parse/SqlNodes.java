package com.querydoctor.parse;

import com.querydoctor.model.query.SqlIdentifiers;
import com.querydoctor.model.query.TextRange;
import java.util.Locale;
import java.util.Optional;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.JdbcNamedParameter;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.parser.ASTNodeAccess;
import net.sf.jsqlparser.parser.Node;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.Select;

/**
 * Small questions about one node of the parser: what it is, what it is called and where it stands.
 */
final class SqlNodes {

    private SqlNodes() {
    }

    static boolean isColumn(Expression expression) {
        return expression instanceof Column column && !isBooleanWord(column);
    }

    static boolean isBooleanWord(Column column) {
        return column.toString().toLowerCase(Locale.ROOT).matches("true|false");
    }

    /** PostgreSQL folds a bare name to lower case and keeps a quoted one as written. */
    static String name(String written) throws UnsupportedSqlException {
        if (written.length() > 2 && written.startsWith("\"") && written.endsWith("\"")) {
            return written.substring(1, written.length() - 1).replace("\"\"", "\"");
        }
        String folded = written.toLowerCase(Locale.ROOT);
        if (!folded.matches("[\\p{L}_][\\p{L}\\p{N}_$]*") || SqlIdentifiers.isReserved(folded)) {
            throw new UnsupportedSqlException("The name " + written + " is not supported without double quotes.");
        }
        return folded;
    }

    /** Rejects a node that carries syntax beyond the parts that were looked at. */
    static void requirePlain(Expression node, String expected) throws UnsupportedSqlException {
        if (!node.toString().equals(expected)) {
            throw unsupported("This expression uses syntax that is not supported.", node);
        }
    }

    static String describe(Expression expression) {
        return switch (expression) {
            case OrExpression e -> "OR";
            case NotExpression e -> "NOT";
            case InExpression e -> "IN";
            case LikeExpression e -> "LIKE";
            case IsNullExpression e -> "IS NULL";
            case Select e -> "a subquery";
            case Function e -> "a function call";
            case JdbcNamedParameter e -> "a named placeholder (write it as $1)";
            case Column e -> "a column";
            case LongValue e -> "a number";
            default -> "an unsupported expression";
        };
    }

    static UnsupportedSqlException unsupported(String reason, Object node) {
        return new UnsupportedSqlException(reason, range(node));
    }

    /** JSqlParser counts characters from 1 and puts the end behind the last one. */
    static Optional<TextRange> range(Object node) {
        if (node instanceof ASTNodeAccess access && access.getASTNode() != null) {
            Node position = access.getASTNode();
            return Optional.of(new TextRange(position.jjtGetFirstToken().absoluteBegin - 1,
                    position.jjtGetLastToken().absoluteEnd - 1));
        }
        return Optional.empty();
    }
}
