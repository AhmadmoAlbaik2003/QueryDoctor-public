package com.querydoctor.parse;

import static com.querydoctor.parse.SqlNodes.describe;
import static com.querydoctor.parse.SqlNodes.isColumn;
import static com.querydoctor.parse.SqlNodes.name;
import static com.querydoctor.parse.SqlNodes.range;
import static com.querydoctor.parse.SqlNodes.requirePlain;
import static com.querydoctor.parse.SqlNodes.unsupported;

import com.querydoctor.model.query.ColumnRef;
import com.querydoctor.model.query.Predicate;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.query.SortKey;
import com.querydoctor.model.query.TypedParameter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.SelectItem;

/**
 * Has the statement parsed and turns it into {@link QueryFeatures}. Every expression must match one of the
 * supported forms; anything else is rejected, so no function of the user is ever planned.
 *
 * <p>The catalog is not known yet. Whether a table and its columns exist is checked later.
 */
public final class SqlFeatureExtractor {

    /**
     * Checks the statement and finds its features.
     *
     * @param parameters sample values for $1, $2, ...
     */
    public CheckedStatement extract(String sql, List<TypedParameter> parameters) throws UnsupportedSqlException {
        PlainSelect select = new SqlParserAdapter().parse(sql);
        QueryFeatures features = extract(select, parameters.size());
        return new CheckedStatement(features, PlannableSql.of(select, parameters));
    }

    /** @param parameterCount number of sample values supplied for $1, $2, ... */
    QueryFeatures extract(PlainSelect select, int parameterCount) throws UnsupportedSqlException {
        return new Extraction(parameterCount).run(select);
    }

    private static final class Extraction {

        private final TableScope scope = new TableScope();
        private final ConditionReader conditions;
        private final List<Predicate> predicates = new ArrayList<>();
        private final List<ColumnRef> projections = new ArrayList<>();
        /** The SELECT list as ORDER BY sees it. A null value means that the name is ambiguous. */
        private final Map<String, ColumnRef> outputNames = new HashMap<>();

        Extraction(int parameterCount) {
            this.conditions = new ConditionReader(scope, new Constants(parameterCount));
        }

        QueryFeatures run(PlainSelect select) throws UnsupportedSqlException {
            List<Join> joins = SqlParserAdapter.joins(select);
            scope.add(select.getFromItem());
            for (Join join : joins) {
                scope.add(join.getFromItem());
            }
            for (SelectItem<?> item : select.getSelectItems()) {
                addProjection(item);
            }
            for (Join join : joins) {
                for (Expression condition : join.getOnExpressions()) {
                    predicates.addAll(conditions.read(condition));
                }
            }
            if (select.getWhere() != null) {
                predicates.addAll(conditions.read(select.getWhere()));
            }
            return new QueryFeatures(scope.tables(), predicates,
                    sortKeys(select.getOrderByElements()), projections, limit(select.getLimit()));
        }

        private void addProjection(SelectItem<?> item) throws UnsupportedSqlException {
            Expression expression = item.getExpression();
            if (expression instanceof AllTableColumns all) {
                requirePlain(all, all.getTable() + ".*");
                projections.add(new ColumnRef(scope.aliasOf(all.getTable(), all), ColumnRef.ALL));
            } else if (expression instanceof AllColumns all) {
                requirePlain(all, "*");
                scope.tables().forEach(table -> projections.add(new ColumnRef(table.alias(), ColumnRef.ALL)));
            } else if (isColumn(expression)) {
                ColumnRef ref = scope.resolve((Column) expression);
                projections.add(ref);
                String output = item.getAlias() == null ? ref.column() : name(item.getAlias().getName());
                boolean ambiguous = outputNames.containsKey(output) && !ref.equals(outputNames.get(output));
                outputNames.put(output, ambiguous ? null : ref);
            } else {
                throw unsupported("Only columns can be selected, but the SELECT list has "
                        + describe(expression) + ".", expression);
            }
        }

        private List<SortKey> sortKeys(List<OrderByElement> elements) throws UnsupportedSqlException {
            List<SortKey> keys = new ArrayList<>();
            for (OrderByElement element : elements == null ? List.<OrderByElement>of() : elements) {
                Expression expression = element.getExpression();
                if (element.getWithFill() != null || element.isMysqlWithRollup()) {
                    throw unsupported("This form of ORDER BY is not supported.", expression);
                }
                boolean descending = !element.isAsc();
                boolean nullsFirst = element.getNullOrdering() == null
                        ? descending
                        : element.getNullOrdering() == OrderByElement.NullOrdering.NULLS_FIRST;
                keys.add(new SortKey(sortColumn(expression), descending, nullsFirst,
                        range(expression).orElseThrow()));
            }
            return keys;
        }

        /** PostgreSQL looks for a bare ORDER BY name in the SELECT list first, then in the tables. */
        private ColumnRef sortColumn(Expression expression) throws UnsupportedSqlException {
            if (!isColumn(expression)) {
                throw unsupported("ORDER BY supports only plain columns, but it has "
                        + describe(expression) + ".", expression);
            }
            Column column = (Column) expression;
            if (column.getTable() == null) {
                String name = name(column.getColumnName());
                if (outputNames.containsKey(name)) {
                    if (outputNames.get(name) == null) {
                        throw unsupported("The ORDER BY name " + name + " is ambiguous.", column);
                    }
                    return outputNames.get(name);
                }
            }
            return scope.resolve(column);
        }
    }

    private static Optional<Long> limit(Limit limit) throws UnsupportedSqlException {
        if (limit == null) {
            return Optional.empty();
        }
        if (limit.getOffset() != null || limit.getByExpressions() != null
                || !(limit.getRowCount() instanceof LongValue rows)) {
            throw unsupported("LIMIT must be a fixed number.", limit.getRowCount());
        }
        try {
            return Optional.of(rows.getValue());
        } catch (NumberFormatException e) {
            throw unsupported("The LIMIT is too large.", rows);
        }
    }
}
