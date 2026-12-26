package com.querydoctor.db;

/**
 * Asks for a measured plan, which RUNS the statement. Only the evaluation needs it, so it is not
 * part of the engine. It is in this package because only here SQL can be sent to a session.
 */
public final class MeasuredPlanReader {

    /** @param plannableSql text from {@link com.querydoctor.parse.CheckedStatement} */
    public String json(DatabaseSession session, String plannableSql) throws DatabaseException {
        return session.query("EXPLAIN (ANALYZE, FORMAT JSON) " + plannableSql, row -> row.getString(1)).get(0);
    }
}
