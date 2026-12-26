package com.querydoctor.model.query;

import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Writes names the way PostgreSQL's quote_ident() does. */
public final class SqlIdentifiers {

    private static final Pattern PLAIN = Pattern.compile("[a-z_][a-z0-9_]*");

    /**
     * Words that cannot be a bare column or table name: categories R and T of
     * pg_get_keywords() on PostgreSQL 18.
     */
    private static final Set<String> RESERVED = Set.of("""
            all analyse analyze and any array as asc asymmetric authorization binary both case cast
            check collate collation column concurrently constraint create cross current_catalog
            current_date current_role current_schema current_time current_timestamp current_user
            default deferrable desc distinct do else end except false fetch for foreign freeze from
            full grant group having ilike in initially inner intersect into is isnull join lateral
            leading left like limit localtime localtimestamp natural not notnull null offset on only
            or order outer overlaps placing primary references returning right select session_user
            similar some symmetric system_user table tablesample then to trailing true union unique
            user using variadic verbose when where window with""".split("\\s+"));

    /**
     * Words that may be a bare column name, but that quote_ident() quotes anyway: category C of
     * pg_get_keywords(). Without them, an existing index on "timestamp" would not be recognized.
     */
    private static final Set<String> QUOTED = Set.of("""
            between bigint bit boolean char character coalesce dec decimal exists extract float
            greatest grouping inout int integer interval json json_array json_arrayagg json_exists
            json_object json_objectagg json_query json_scalar json_serialize json_table json_value
            least merge_action national nchar none normalize nullif numeric out overlay position
            precision real row setof smallint substring time timestamp treat trim values varchar
            xmlattributes xmlconcat xmlelement xmlexists xmlforest xmlnamespaces xmlparse xmlpi
            xmlroot xmlserialize xmltable""".split("\\s+"));

    private SqlIdentifiers() {
    }

    public static boolean isReserved(String name) {
        return RESERVED.contains(name);
    }

    public static String quote(String name) {
        if (PLAIN.matcher(name).matches() && !isReserved(name) && !QUOTED.contains(name)) {
            return name;
        }
        return '"' + name.replace("\"", "\"\"") + '"';
    }

    public static String qualified(Optional<String> schema, String name) {
        return schema.map(s -> quote(s) + ".").orElse("") + quote(name);
    }
}
