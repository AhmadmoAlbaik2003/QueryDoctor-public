package com.querydoctor.parse;

import com.querydoctor.model.query.QueryFeatures;

/**
 * A statement of the supported subset. Only {@link SqlFeatureExtractor} makes one.
 *
 * @param plannableSql the text that PostgreSQL may plan, written from the checked statement and
 *                     never copied from the input
 */
public record CheckedStatement(QueryFeatures features, String plannableSql) {

    /** Leaves the SQL out, because it must never reach a log (NFR-02). */
    @Override
    public String toString() {
        return "CheckedStatement[]";
    }
}
