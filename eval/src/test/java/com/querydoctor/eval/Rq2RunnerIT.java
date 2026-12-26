package com.querydoctor.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.TestDatabase;
import com.querydoctor.eval.Rq2Runner.Method;
import com.querydoctor.eval.Rq2Runner.Result;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** RQ2 on the running query against a real PostgreSQL with HypoPG. */
class Rq2RunnerIT {

    @TempDir
    Path dir;

    @Test
    void comparesTheSearchWithTheReferences() throws Exception {
        Files.writeString(dir.resolve("R.sql"), """
                SELECT id, total_amount, created_at FROM orders
                WHERE customer_id = 128 AND status = 'PAID'
                  AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
                ORDER BY created_at DESC LIMIT 20;""");
        Rq2Runner runner = new Rq2Runner();
        runner.run(FindingsCollector.statements(dir), TestDatabase.reader("qd_small"));

        assertTrue(runner.skipped().isEmpty(), runner.skipped().toString());
        List<Result> results = runner.results();
        assertEquals(2 + 9, results.size());
        Result full = results.get(0);
        assertEquals(Method.FULL, full.method());
        assertEquals(15, full.tested());
        assertEquals(15 + 2, full.plannerCalls());
        assertTrue(full.bestReduction() > 0.9);
        Result single = results.get(1);
        assertEquals(3, single.tested());
        assertTrue(single.shareOfFull() <= 1.0 + 1e-9);
        for (Result beam : results.subList(2, results.size())) {
            assertEquals(Method.BEAM, beam.method());
            assertTrue(beam.tested() <= beam.budget());
            assertTrue(beam.shareOfFull() > 0.95, beam.toString());
        }
    }
}
