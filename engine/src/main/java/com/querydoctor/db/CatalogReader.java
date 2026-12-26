package com.querydoctor.db;

import com.querydoctor.model.query.ColumnRef;
import com.querydoctor.model.query.Predicate;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.query.SortKey;
import com.querydoctor.model.query.SqlIdentifiers;
import com.querydoctor.model.query.TableRef;
import com.querydoctor.model.schema.ColumnMetadata;
import com.querydoctor.model.schema.IndexKey;
import com.querydoctor.model.schema.IndexMetadata;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.model.schema.TableMetadata;
import com.querydoctor.parse.UnsupportedSqlException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Reads the tables of the query and their indexes. It also does the second check of Section 3.9:
 * every name must be an ordinary table or one of its columns, with a type whose operators are
 * built in. Only then may the statement be planned.
 */
public final class CatalogReader {

    /**
     * A type can be a B-tree key when a default operator class exists for it, or for a type with
     * the same storage (varchar uses the one of text). Enums and ranges share general ones, and an
     * array needs one for its elements.
     */
    private static final String COLUMNS = """
            SELECT a.attname, pg_catalog.format_type(a.atttypid, a.atttypmod),
                   b.typtype = 'e' OR b.typnamespace = 'pg_catalog'::regnamespace AS built_in,
                   b.typtype IN ('e', 'r', 'm') OR EXISTS (
                       SELECT 1 FROM pg_catalog.pg_opclass o
                       JOIN pg_catalog.pg_am am ON am.oid = o.opcmethod AND am.amname = 'btree'
                       WHERE o.opcdefault AND (o.opcintype = COALESCE(e.oid, b.oid) OR EXISTS (
                           SELECT 1 FROM pg_catalog.pg_cast c
                           WHERE c.castsource = COALESCE(e.oid, b.oid) AND c.casttarget = o.opcintype
                             AND c.castmethod = 'b' AND c.castcontext = 'i'))) AS btree_key
            FROM pg_catalog.pg_attribute a
            JOIN pg_catalog.pg_type t ON t.oid = a.atttypid
            JOIN pg_catalog.pg_type b ON b.oid = CASE WHEN t.typtype = 'd' THEN t.typbasetype ELSE t.oid END
            LEFT JOIN pg_catalog.pg_type e ON e.typarray = b.oid
            WHERE a.attrelid = ?::oid AND a.attnum > 0 AND NOT a.attisdropped
            ORDER BY a.attnum""";

    private static final String INDEXES = """
            SELECT c.relname, am.amname, i.indnkeyatts,
                   i.indisvalid AND i.indisready AND i.indislive AS valid,
                   pg_catalog.pg_get_expr(i.indpred, i.indrelid) AS predicate,
                   k.n, pg_catalog.pg_get_indexdef(i.indexrelid, k.n, false) AS expression,
                   (i.indoption[k.n - 1] & 1) <> 0 AS descending,
                   (i.indoption[k.n - 1] & 2) <> 0 AS nulls_first,
                   CASE WHEN co.oid <> COALESCE(a.attcollation, ty.typcollation)
                        THEN 'COLLATE ' || quote_ident(cn.nspname) || '.' || quote_ident(co.collname) END AS collation,
                   CASE WHEN NOT o.opcdefault
                        THEN quote_ident(opn.nspname) || '.' || quote_ident(o.opcname) END AS opclass
            FROM pg_catalog.pg_index i
            JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid
            JOIN pg_catalog.pg_am am ON am.oid = c.relam
            CROSS JOIN LATERAL generate_series(1, i.indnatts) AS k(n)
            LEFT JOIN pg_catalog.pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = i.indkey[k.n - 1]
                                               AND i.indkey[k.n - 1] <> 0
            LEFT JOIN pg_catalog.pg_attribute ia ON ia.attrelid = i.indexrelid AND ia.attnum = k.n
            LEFT JOIN pg_catalog.pg_type ty ON ty.oid = ia.atttypid
            LEFT JOIN pg_catalog.pg_collation co ON co.oid = i.indcollation[k.n - 1]
            LEFT JOIN pg_catalog.pg_namespace cn ON cn.oid = co.collnamespace
            LEFT JOIN pg_catalog.pg_opclass o ON o.oid = i.indclass[k.n - 1]
            LEFT JOIN pg_catalog.pg_namespace opn ON opn.oid = o.opcnamespace
            WHERE i.indrelid = ?::oid
            ORDER BY c.relname, k.n""";

    private record Relation(long oid, String schema, String name, String kind, float rows, boolean stale,
            boolean system) {
    }

    private record Column(ColumnMetadata metadata, boolean builtIn) {
    }

    private record IndexPart(String index, String method, int keyCount, boolean valid, String predicate,
            int position, IndexKey key) {
    }

    public SchemaMetadata read(DatabaseSession session, QueryFeatures features)
            throws DatabaseException, UnsupportedSqlException {
        Map<Long, TableMetadata> tables = new LinkedHashMap<>();
        List<IndexMetadata> indexes = new ArrayList<>();
        Map<String, List<Column>> columnsByAlias = new HashMap<>();
        Map<String, Long> oidByAlias = new HashMap<>();
        for (TableRef ref : features.tables()) {
            Relation relation = relation(session, ref);
            List<Column> columns = session.query(COLUMNS, CatalogReader::column, relation.oid());
            columnsByAlias.put(ref.alias(), columns);
            oidByAlias.put(ref.alias(), relation.oid());
            if (!tables.containsKey(relation.oid())) {
                // PostgreSQL stores -1 until the table is analyzed for the first time.
                Optional<Long> rows = relation.rows() < 0 ? Optional.empty() : Optional.of((long) relation.rows());
                tables.put(relation.oid(), new TableMetadata(relation.oid(), relation.schema(), relation.name(),
                        rows, relation.stale(), columns.stream().map(Column::metadata).toList()));
                indexes.addAll(indexes(session, relation.oid()));
            }
        }
        checkColumns(features, columnsByAlias);
        return new SchemaMetadata(List.copyOf(tables.values()), indexes, oidByAlias);
    }

    private static Relation relation(DatabaseSession session, TableRef ref)
            throws DatabaseException, UnsupportedSqlException {
        String name = SqlIdentifiers.qualified(ref.schema(), ref.name());
        List<Relation> found = session.query("""
                SELECT c.oid::bigint, n.nspname, c.relname, c.relkind::text, c.reltuples,
                       -- the rule by which autovacuum decides that a table needs ANALYZE
                       COALESCE(s.n_mod_since_analyze > 50 + 0.1 * c.reltuples, false),
                       n.nspname IN ('pg_catalog', 'information_schema', 'pg_toast')
                FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                LEFT JOIN pg_catalog.pg_stat_user_tables s ON s.relid = c.oid
                WHERE c.oid = pg_catalog.to_regclass(?)""",
                row -> new Relation(row.getLong(1), row.getString(2), row.getString(3), row.getString(4),
                        row.getFloat(5), row.getBoolean(6), row.getBoolean(7)), name);
        if (found.isEmpty()) {
            throw new UnsupportedSqlException("The table " + name + " does not exist or cannot be seen.");
        }
        Relation relation = found.get(0);
        if (relation.system()) {
            throw new UnsupportedSqlException("The system table " + name + " cannot be analyzed.");
        }
        String problem = switch (relation.kind()) {
            case "r" -> null;
            case "v", "m" -> "a view";
            case "p" -> "a partitioned table";
            case "f" -> "a foreign table";
            default -> "not a table";
        };
        if (problem != null) {
            throw new UnsupportedSqlException(name + " is " + problem + ". Only ordinary tables are supported.");
        }
        return relation;
    }

    private static Column column(ResultSet row) throws SQLException {
        return new Column(new ColumnMetadata(row.getString(1), row.getString(2), row.getBoolean("btree_key")),
                row.getBoolean("built_in"));
    }

    /** Operators of a user-defined type could run user code while PostgreSQL plans the statement. */
    private static void checkColumns(QueryFeatures features, Map<String, List<Column>> columnsByAlias)
            throws UnsupportedSqlException {
        for (ColumnRef ref : features.projections()) {
            if (!ref.column().equals(ColumnRef.ALL)) {
                column(ref, columnsByAlias);
            }
        }
        List<ColumnRef> compared = Stream.concat(
                features.predicates().stream().map(Predicate::column),
                Stream.concat(features.predicates().stream().flatMap(p -> p.joinColumn().stream()),
                        features.sortKeys().stream().map(SortKey::column))).toList();
        for (ColumnRef ref : compared) {
            if (!column(ref, columnsByAlias).builtIn()) {
                throw new UnsupportedSqlException("The column " + ref.column()
                        + " has a user-defined type, so it cannot be used in a condition or ORDER BY.");
            }
        }
    }

    private static Column column(ColumnRef ref, Map<String, List<Column>> columnsByAlias)
            throws UnsupportedSqlException {
        return columnsByAlias.get(ref.tableAlias()).stream()
                .filter(c -> c.metadata().name().equals(ref.column())).findFirst()
                .orElseThrow(() -> new UnsupportedSqlException(
                        "The column " + ref.column() + " does not exist in " + ref.tableAlias() + "."));
    }

    private static List<IndexMetadata> indexes(DatabaseSession session, long table) throws DatabaseException {
        Map<String, List<IndexPart>> parts = new LinkedHashMap<>();
        for (IndexPart part : session.query(INDEXES, CatalogReader::indexPart, table)) {
            parts.computeIfAbsent(part.index(), name -> new ArrayList<>()).add(part);
        }
        return parts.values().stream().map(list -> {
            IndexPart first = list.get(0);
            return new IndexMetadata(first.index(), table, first.method(),
                    list.stream().filter(p -> p.position() <= p.keyCount()).map(IndexPart::key).toList(),
                    list.stream().filter(p -> p.position() > p.keyCount()).map(p -> p.key().expression()).toList(),
                    Optional.ofNullable(first.predicate()), first.valid());
        }).toList();
    }

    private static IndexPart indexPart(ResultSet row) throws SQLException {
        String options = String.join(" ", Arrays.asList(row.getString("collation"), row.getString("opclass"))
                .stream().filter(option -> option != null).toList());
        IndexKey key = new IndexKey(row.getString("expression"), options,
                row.getBoolean("descending"), row.getBoolean("nulls_first"));
        return new IndexPart(row.getString("relname"), row.getString("amname"), row.getInt("indnkeyatts"),
                row.getBoolean("valid"), row.getString("predicate"), row.getInt("n"), key);
    }
}
