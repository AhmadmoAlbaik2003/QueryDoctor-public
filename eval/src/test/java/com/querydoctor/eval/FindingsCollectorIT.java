package com.querydoctor.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.TestDatabase;
import com.querydoctor.eval.FindingsCollector.Mode;
import com.querydoctor.eval.FindingsCollector.Row;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** RQ1 findings from a real PostgreSQL, on estimated and measured plans. */
class FindingsCollectorIT {

    @TempDir
    Path dir;

    @Test
    void collectsBothModes() throws Exception {
        Files.writeString(dir.resolve("A.sql"), """
                SELECT id FROM orders WHERE customer_id = 128 AND status = 'PAID'
                ORDER BY created_at DESC LIMIT 20;""");
        Files.writeString(dir.resolve("B.sql"), "SELECT id FROM orders WHERE id = 5;");
        Files.writeString(dir.resolve("notes.txt"), "not a statement");

        List<Row> rows = new FindingsCollector().collect(FindingsCollector.statements(dir),
                TestDatabase.reader("qd_small"));

        assertEquals(4, rows.size());
        assertEquals(List.of("A", "A", "B", "B"), rows.stream().map(Row::statement).toList());
        assertEquals(List.of(Mode.ESTIMATED, Mode.MEASURED, Mode.ESTIMATED, Mode.MEASURED),
                rows.stream().map(Row::mode).toList());
        rows.forEach(row -> assertEquals("COMPLETED", row.status(), row.toString()));
        assertTrue(rows.get(0).rules().contains("SortUnderLimit"));
        assertTrue(rows.get(1).rules().contains("SortUnderLimit"));
        assertTrue(rows.get(2).rules().isEmpty() && rows.get(3).rules().isEmpty());
    }
}
