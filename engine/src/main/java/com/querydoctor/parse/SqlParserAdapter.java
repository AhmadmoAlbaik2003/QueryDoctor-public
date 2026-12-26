package com.querydoctor.parse;

import java.util.List;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;

/**
 * Wraps JSqlParser and checks the clauses of the statement. The expressions inside the
 * clauses are checked by {@link SqlFeatureExtractor}.
 *
 * <p>The SQL sent to PostgreSQL must be {@code toString()} of the returned statement and not
 * the submitted text. PostgreSQL then plans exactly what was checked here, even where the two
 * parsers would read the original text differently.
 */
final class SqlParserAdapter {

    static final int MAX_SQL_LENGTH = 10_000;

    PlainSelect parse(String sql) throws UnsupportedSqlException {
        reject(sql.isBlank(), "There is no SQL statement to analyze.");
        reject(sql.length() > MAX_SQL_LENGTH,
                "The statement is longer than " + MAX_SQL_LENGTH + " characters.");
        // PostgreSQL cannot receive one, and the driver would close the connection.
        reject(sql.indexOf('\0') >= 0, "The statement contains a zero character.");
        try {
            PlainSelect select = plainSelect(onlyStatement(sql));
            checkClauses(select);
            return select;
        } catch (StackOverflowError e) {
            // JSqlParser prints nested expressions recursively.
            throw new UnsupportedSqlException("The statement is too complex to analyze.");
        }
    }

    private static Statement onlyStatement(String sql) throws UnsupportedSqlException {
        List<? extends Statement> statements;
        try {
            // CCJSqlParserUtil.parse() would silently drop everything after the first statement.
            statements = CCJSqlParserUtil.parseStatements(sql);
        } catch (JSQLParserException e) {
            // The cause is left out because its message repeats the SQL text.
            throw new UnsupportedSqlException(
                    "The statement could not be parsed. Check it for a syntax error.");
        }
        reject(statements.size() != 1, "Select exactly one statement.");
        return statements.get(0);
    }

    private static PlainSelect plainSelect(Statement statement) throws UnsupportedSqlException {
        if (!(statement instanceof Select query)) {
            throw new UnsupportedSqlException("Only SELECT statements can be analyzed.");
        }
        reject(query.getWithItemsList() != null && !query.getWithItemsList().isEmpty(),
                "WITH queries (CTEs) are not supported.");
        reject(query instanceof SetOperationList, "UNION, INTERSECT and EXCEPT are not supported.");
        if (!(query instanceof PlainSelect select)) {
            throw new UnsupportedSqlException("Only a plain SELECT ... FROM statement is supported.");
        }
        return select;
    }

    private static void checkClauses(PlainSelect select) throws UnsupportedSqlException {
        reject(select.getForMode() != null || select.getForClause() != null,
                "Locking clauses such as FOR UPDATE are not supported.");
        reject(select.getIntoTables() != null, "SELECT INTO is not supported because it creates a table.");
        reject(select.getDistinct() != null, "DISTINCT is not supported.");
        reject(select.getGroupBy() != null || select.getHaving() != null,
                "GROUP BY and HAVING are not supported.");
        reject(select.getOffset() != null, "OFFSET is not supported.");
        reject(select.getFetch() != null, "FETCH FIRST is not supported. Write LIMIT instead.");
        reject(select.getFromItem() == null, "The statement reads no table.");

        checkTable(select.getFromItem());
        for (Join join : joins(select)) {
            checkJoin(join);
        }

        // Everything else is refused by rebuilding the statement from the supported clauses.
        // A clause that is not copied makes the text differ, so a rare clause that the parser
        // knows and this class does not cannot slip through.
        PlainSelect supported = new PlainSelect();
        supported.setSelectItems(select.getSelectItems());
        supported.setFromItem(select.getFromItem());
        supported.setJoins(select.getJoins());
        supported.setWhere(select.getWhere());
        supported.setOrderByElements(select.getOrderByElements());
        supported.setLimit(select.getLimit());
        reject(!supported.toString().equals(select.toString()),
                "The statement uses a clause that is not supported.");
    }

    private static void checkJoin(Join join) throws UnsupportedSqlException {
        checkTable(join.getFromItem());
        reject(join.isOuter() || join.isLeft() || join.isRight() || join.isFull(),
                "Outer joins are not supported, only inner joins.");
        reject(join.isNatural() || !join.getUsingColumns().isEmpty(),
                "NATURAL and USING joins are not supported. Write the condition with ON.");
        String table = join.getFromItem().toString();
        boolean plain;
        if (join.isSimple()) {
            plain = join.toString().equals(table);
        } else {
            plain = join.getOnExpressions().size() == 1 && join.toString().equals(
                    (join.isInner() ? "INNER " : "") + "JOIN " + table + " ON "
                            + join.getOnExpressions().iterator().next());
        }
        reject(!plain, "This kind of join is not supported. Use an inner join with one ON condition.");
    }

    private static void checkTable(FromItem item) throws UnsupportedSqlException {
        reject(item instanceof Select, "Subqueries are not supported.");
        reject(!(item instanceof Table), "Only ordinary tables can be used in FROM.");
        Table table = (Table) item;
        String expected = (table.getSchemaName() == null ? "" : table.getSchemaName() + ".") + table.getName();
        if (table.getAlias() != null) {
            expected += (table.getAlias().isUseAs() ? " AS " : " ") + table.getAlias().getName();
        }
        reject(!expected.equals(table.toString()),
                "Only a table name with an optional schema and alias can be used in FROM.");
    }

    static List<Join> joins(PlainSelect select) {
        return select.getJoins() == null ? List.of() : select.getJoins();
    }

    private static void reject(boolean condition, String reason) throws UnsupportedSqlException {
        if (condition) {
            throw new UnsupportedSqlException(reason);
        }
    }
}
