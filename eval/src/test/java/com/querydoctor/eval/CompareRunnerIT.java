package com.querydoctor.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.AdvisedIndex;
import com.querydoctor.db.TestDatabase;
import com.querydoctor.eval.CompareRunner.Result;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The comparison on the benchmark database of the test server, with given advice and few runs. */
class CompareRunnerIT {

    @TempDir
    Path dir;

    @Test
    void measuresSetsOfIndexesAndLeavesNothingBehind() throws Exception {
        Files.writeString(dir.resolve("A.sql"), """
                SELECT id, total_amount, created_at FROM orders
                WHERE customer_id = 128 AND status = 'PAID' ORDER BY created_at DESC LIMIT 20;""");
        Files.writeString(dir.resolve("B.sql"), "SELECT count(*) FROM orders WHERE customer_id = 128;");
        AdvisedIndex customer = new AdvisedIndex("public.orders", "customer_id");
        AdvisedIndex status = new AdvisedIndex("public.orders", "status");
        Map<String, Advice> advice = Map.of("index_advisor", new Advice(Set.of(customer, status), ""),
                "dexter", new Advice(Set.of(), ""));
        CompareRunner runner = new CompareRunner();
        runner.run(FindingsCollector.statements(dir), Map.of("A", advice, "B", advice), TestDatabase.benchOwner(),
                TestDatabase.BENCH_ID, 3, new PrintStream(OutputStream.nullOutputStream()));

        List<Result> results = runner.results();
        assertEquals(6, results.size());
        Result own = results.get(0);
        assertEquals("[orders (customer_id, status, created_at DESC)]", own.advice().indexes().toString());
        assertTrue(own.shareOfBest() > 0.95, own.toString());
        assertTrue(own.measuredReduction() > 0, own.toString());
        Result set = results.get(1);
        assertTrue(set.estimatedReduction() > 0.3 && set.sizeMb() > 0, set.toString());
        Result none = results.get(2);
        assertEquals(0, none.estimatedReduction());
        assertEquals(0, none.measuredReduction());
        // The engine refuses B, but the advice of the others still counts.
        assertFalse(results.get(3).advice().answered());
        assertTrue(results.get(4).measuredReduction() > 0, results.get(4).toString());
        try (var connection = TestDatabase.adminConnection("qd_bench"); var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT count(*) FROM pg_class WHERE relname LIKE 'qd!_compare!_%' ESCAPE '!'")) {
            rows.next();
            assertEquals(0, rows.getInt(1));
        }
    }
}
