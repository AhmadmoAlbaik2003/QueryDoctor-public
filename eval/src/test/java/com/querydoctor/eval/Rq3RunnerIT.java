package com.querydoctor.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.TestDatabase;
import com.querydoctor.eval.Rq3Runner.Result;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** RQ3 on the benchmark database of the test server, with few runs. */
class Rq3RunnerIT {

    @TempDir
    Path dir;

    @Test
    void measuresEveryRecommendationAndReportsAProblem() throws Exception {
        Files.writeString(dir.resolve("A.sql"), """
                SELECT id, total_amount, created_at FROM orders
                WHERE customer_id = 128 AND status = 'PAID'
                  AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
                ORDER BY created_at DESC LIMIT 20;""");
        Files.writeString(dir.resolve("B.sql"), "UPDATE orders SET status = 'x';");
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        Rq3Runner runner = new Rq3Runner(3);
        runner.run(FindingsCollector.statements(dir), TestDatabase.benchOwner(), TestDatabase.BENCH_ID,
                new PrintStream(log, true, StandardCharsets.UTF_8));

        assertFalse(runner.results().isEmpty());
        Result best = runner.results().get(0);
        assertEquals("A", best.statement());
        assertEquals("orders (customer_id, status, created_at DESC)", best.index());
        assertTrue(best.predictedReduction() > 0.9);
        assertTrue(best.indexUsed());
        assertEquals(Optional.of(true), best.directionAgrees());
        assertFalse(best.slowdown());
        assertEquals(1, runner.problems().size());
        assertEquals("B", runner.problems().get(0).statement());
        assertTrue(log.toString(StandardCharsets.UTF_8).contains("A COMPLETED"));
    }
}
