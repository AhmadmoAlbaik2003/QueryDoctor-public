package com.querydoctor.parse;

import static com.querydoctor.parse.SqlNodes.name;
import static com.querydoctor.parse.SqlNodes.requirePlain;
import static com.querydoctor.parse.SqlNodes.unsupported;

import com.querydoctor.model.query.ColumnRef;
import com.querydoctor.model.query.TableRef;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.FromItem;

/**
 * The tables of the FROM clause by alias, and the search of a column in them.
 */
final class TableScope {

    private final Map<String, TableRef> tables = new LinkedHashMap<>();

    void add(FromItem item) throws UnsupportedSqlException {
        Table table = (Table) item;
        String name = name(table.getName());
        String alias = table.getAlias() == null ? name : name(table.getAlias().getName());
        Optional<String> schema = table.getSchemaName() == null
                ? Optional.empty() : Optional.of(name(table.getSchemaName()));
        if (tables.putIfAbsent(alias, new TableRef(schema, name, alias)) != null) {
            throw unsupported("The table name or alias " + alias + " is used twice.", table);
        }
    }

    /** In the order of the statement. */
    List<TableRef> tables() {
        return List.copyOf(tables.values());
    }

    ColumnRef resolve(Column column) throws UnsupportedSqlException {
        Table table = column.getTable();
        requirePlain(column, (table == null ? "" : table + ".") + column.getColumnName());
        String name = name(column.getColumnName());
        if (table != null) {
            return new ColumnRef(aliasOf(table, column), name);
        }
        if (tables.size() > 1) {
            throw unsupported("The column " + name + " needs a table name or alias in front of it, "
                    + "because the query reads several tables.", column);
        }
        return new ColumnRef(tables.keySet().iterator().next(), name);
    }

    String aliasOf(Table table, Expression source) throws UnsupportedSqlException {
        if (table.getSchemaName() != null) {
            throw unsupported("Use the table alias instead of a schema name in front of a column.", source);
        }
        String alias = name(table.getName());
        if (!tables.containsKey(alias)) {
            throw unsupported("The table or alias " + alias + " is not in the FROM clause.", source);
        }
        return alias;
    }
}
