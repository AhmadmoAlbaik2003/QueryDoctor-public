package com.querydoctor.db;

/**
 * A B-tree index as any of the compared tools suggests it.
 *
 * @param table   SQL text without the schema public, so that equal advice of two tools is equal
 * @param columns SQL text of the keys without brackets
 */
public record AdvisedIndex(String table, String columns) {

    public AdvisedIndex {
        table = table.startsWith("public.") ? table.substring("public.".length()) : table;
    }

    /** @param name empty for an index without a name */
    public String ddl(String name) {
        return "CREATE INDEX " + (name.isEmpty() ? "" : name + " ") + "ON public." + table + " (" + columns + ")";
    }

    @Override
    public String toString() {
        return table + " (" + columns + ")";
    }
}
