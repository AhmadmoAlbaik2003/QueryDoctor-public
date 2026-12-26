package com.querydoctor.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.AdvisedIndex;
import com.querydoctor.eval.CompareRunner.Duel;
import com.querydoctor.eval.CompareRunner.Result;
import com.querydoctor.eval.CompareRunner.Summary;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompareSummaryTest {

    @TempDir
    Path dir;

    private static Result result(String statement, String tool, String columns, double share, double medianWith) {
        Set<AdvisedIndex> indexes = columns.isEmpty() ? Set.of() : Set.of(new AdvisedIndex("t", columns));
        double reduction = (10 - medianWith) / 10;
        return new Result(statement, tool, new Advice(indexes, ""), 0.5, share, 10, medianWith, reduction, 2,
                reduction < -0.02, false);
    }

    @Test
    void countsWhoIsFaster() {
        List<Result> results = List.of(
                result("A", "querydoctor", "a", 1, 1), result("A", "index_advisor", "b", 0.5, 5), result("A", "dexter", "a", 1, 9),
                result("B", "querydoctor", "a", 1, 5), result("B", "index_advisor", "b", 1, 5.4), result("B", "dexter", "b", 1, 2),
                result("C", "querydoctor", "a", 1, 0.05), result("C", "index_advisor", "b", 1, 0.14), result("C", "dexter", "", 0, 10));
        // A: dexter gives the same advice, so another time is only noise. B: 5.4 is within 10%. C: within 0.1 ms.
        assertEquals(List.of(new Duel("index_advisor", 1, 2, 0), new Duel("dexter", 1, 1, 1)), CompareRunner.duels(results));
    }

    @Test
    void summarizesEachToolAndLeavesOutWhatIsUnknown() {
        List<Summary> all = CompareRunner.summarize(List.of(
                result("A", "querydoctor", "a", 1, 2), result("B", "querydoctor", "", Double.NaN, 10),
                result("C", "querydoctor", "a", 0.5, 12)));
        Summary s = all.get(0);
        assertEquals(3, s.answered());
        assertEquals(2, s.withAdvice());
        assertEquals(0.75, s.meanShare(), 1e-9);
        assertEquals(1, s.nearlyBest());
        assertEquals((0.8 + 0 - 0.2) / 3, s.meanMeasured(), 1e-9);
        assertEquals(0, s.medianMeasured(), 1e-9);
        assertEquals(1, s.slower());
    }

    @Test
    void readsTheAdviceOfTheRivals() throws IOException {
        Path file = Files.writeString(dir.resolve("a.csv"), """
                statement,tool,table,columns,error
                S1,index_advisor,public.orders,customer_id,
                S1,index_advisor,public.orders,status,
                S1,dexter,,,
                S2,dexter,,,Could not run explain
                """);
        Map<String, Map<String, Advice>> advice = Advice.read(file);
        assertEquals(Set.of(new AdvisedIndex("orders", "customer_id"), new AdvisedIndex("orders", "status")),
                advice.get("S1").get("index_advisor").indexes());
        assertTrue(advice.get("S1").get("dexter").answered());
        assertFalse(advice.get("S2").get("dexter").answered());
        Files.writeString(file, "something else");
        assertThrows(IOException.class, () -> Advice.read(file));
    }
}
