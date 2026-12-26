package com.querydoctor.model.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.querydoctor.model.query.SqlIdentifiers;
import com.querydoctor.model.schema.IndexKey;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class IndexCandidateTest {

    private static IndexCandidate on(String relation, IndexKey... keys) {
        return new IndexCandidate(1, relation, "btree", List.of(keys), List.of(), Optional.empty(), "sig", "");
    }

    @Test
    void ddlOfTheRunningQueryMatchesTable310() {
        IndexCandidate candidate = on("orders",
                IndexKey.column("customer_id", false),
                IndexKey.column("status", false),
                IndexKey.column("created_at", true));

        assertEquals("CREATE INDEX ON orders (customer_id, status, created_at DESC)", candidate.toDdl());
    }

    @Test
    void namesAreQuotedLikePostgresDoes() {
        // Expected values come from quote_ident() on PostgreSQL 18.
        assertEquals("status", SqlIdentifiers.quote("status"));
        assertEquals("\"order\"", SqlIdentifiers.quote("order"));
        assertEquals("\"left\"", SqlIdentifiers.quote("left"));
        assertEquals("\"Total Amount\"", SqlIdentifiers.quote("Total Amount"));
        assertEquals("\"a\"\"b\"", SqlIdentifiers.quote("a\"b"));
        assertEquals("\"a$b\"", SqlIdentifiers.quote("a$b"));
    }

    @Test
    void awkwardNamesCannotBreakTheDdl() {
        IndexCandidate candidate = on(SqlIdentifiers.qualified(Optional.of("Shop"), "order"),
                IndexKey.column("x) ; DROP TABLE t", false));

        assertEquals("CREATE INDEX ON \"Shop\".\"order\" (\"x) ; DROP TABLE t\")", candidate.toDdl());
    }

    @Test
    void ddlKeepsEveryOptionOfTheDefinition() {
        IndexCandidate candidate = new IndexCandidate(1, "t", "gist",
                List.of(new IndexKey("a", "my_ops", true, false)), List.of("b"), Optional.of("c > 0"), "sig", "");

        assertEquals("CREATE INDEX ON t USING gist (a my_ops DESC NULLS LAST) INCLUDE (b) WHERE c > 0", candidate.toDdl());
    }

    @Test
    void anIndexNeedsAKey() {
        assertThrows(IllegalArgumentException.class, () -> on("orders"));
    }
}
