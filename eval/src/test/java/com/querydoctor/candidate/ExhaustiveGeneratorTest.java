package com.querydoctor.candidate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.schema.ColumnMetadata;
import com.querydoctor.model.schema.IndexKey;
import com.querydoctor.model.schema.IndexMetadata;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.model.schema.TableMetadata;
import com.querydoctor.parse.SqlFeatureExtractor;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ExhaustiveGeneratorTest {

    private static final TableMetadata ORDERS = table(1, "orders", "id", "customer_id", "status", "created_at",
            "total_amount");
    private static final TableMetadata T = table(3, "t", "a", "b", "c", "d", "e", "f", "g", "h");

    private static TableMetadata table(long oid, String name, String... columns) {
        return new TableMetadata(oid, "public", name, Optional.of(100_000L), false,
                Arrays.stream(columns).map(c -> new ColumnMetadata(c, "x", true)).toList());
    }

    private static QueryFeatures features(String sql) throws Exception {
        return new SqlFeatureExtractor().extract(sql, List.of()).features();
    }

    private static List<IndexCandidate> search(int width, QueryFeatures features, IndexMetadata... existing) {
        return new ExhaustiveGenerator(width).generate(features, List.of(),
                new SchemaMetadata(List.of(ORDERS, T), List.of(existing))).kept();
    }

    @Test
    void countsAsEquation24() throws Exception {
        SchemaMetadata metadata = new SchemaMetadata(List.of(ORDERS, T), List.of());
        QueryFeatures running = features("""
                SELECT id, total_amount, created_at FROM orders
                WHERE customer_id = 128 AND status = 'PAID'
                  AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
                ORDER BY created_at DESC LIMIT 20""");
        assertEquals(3, ExhaustiveGenerator.usableColumns(running, metadata));
        List<IndexCandidate> full = search(3, running);
        assertEquals(3 + 3 * 2 + 3 * 2 * 1, full.size());
        assertTrue(full.stream().anyMatch(c -> c.keyList().equals("(customer_id, status, created_at DESC)")));
        assertTrue(full.stream().anyMatch(c -> c.keyList().equals("(created_at DESC, status, customer_id)")));
        assertEquals(3, search(1, running).size());
        IndexMetadata existing = new IndexMetadata("existing", ORDERS.oid(), "btree",
                List.of(IndexKey.column("customer_id", false)), List.of(), Optional.empty(), true);
        assertEquals(14, search(3, running, existing).size(), "an existing index is no suggestion");

        QueryFeatures eight = features(
                "SELECT a FROM t WHERE a = 1 AND b = 2 AND c = 3 AND d = 4 AND e = 5 AND f = 6 AND g = 7 AND h = 8");
        assertEquals(8, ExhaustiveGenerator.usableColumns(eight, metadata));
        assertEquals(8 + 8 * 7 + 8 * 7 * 6, search(3, eight).size());
    }
}
