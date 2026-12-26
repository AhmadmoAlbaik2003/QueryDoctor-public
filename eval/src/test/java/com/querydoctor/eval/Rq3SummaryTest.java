package com.querydoctor.eval;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.eval.Rq3Runner.Result;
import com.querydoctor.eval.Rq3Runner.Summary;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class Rq3SummaryTest {

    @Test
    void spearmanOfKnownCases() {
        assertEquals(1.0, Rq3Runner.spearman(new double[] {1, 2, 3, 4}, new double[] {10, 20, 30, 99}), 1e-9);
        assertEquals(-1.0, Rq3Runner.spearman(new double[] {1, 2, 3}, new double[] {3, 2, 1}), 1e-9);
        // x ranks 1..5, y ranks 2,1,4,3,5: 1 - 6 * 4 / (5 * 24) = 0.8.
        assertEquals(0.8, Rq3Runner.spearman(new double[] {1, 2, 3, 4, 5}, new double[] {2, 1, 4, 3, 5}), 1e-9);
        assertTrue(Double.isNaN(Rq3Runner.spearman(new double[] {1}, new double[] {1})));
        assertTrue(Double.isNaN(Rq3Runner.spearman(new double[] {1, 1, 1}, new double[] {1, 2, 3})));
    }

    @Test
    void tiesShareTheirAverageRank() {
        assertArrayEquals(new double[] {1, 2.5, 2.5, 4}, Rq3Runner.ranks(new double[] {0.1, 0.5, 0.5, 0.9}));
    }

    private static Result result(double predicted, double measured, Optional<Boolean> agrees, boolean slower,
            boolean clear, boolean used) {
        return new Result("S", "t (a)", predicted, predicted, measured, 10, 1, 1, 0.1, used, agrees, slower, clear,
                "HIGH");
    }

    @Test
    void summarizesAgreementSlowdownsAndUnusedIndexes() {
        Summary s = Rq3Runner.summarize(List.of(
                result(0.9, 0.8, Optional.of(true), false, false, true),
                result(0.5, 0.6, Optional.of(true), false, false, true),
                result(0.3, -0.2, Optional.of(false), true, true, true),
                result(Double.NaN, -0.1, Optional.empty(), true, false, false)));
        assertEquals(4, s.measured());
        assertEquals(3, s.withPrediction());
        assertEquals(2, s.agree());
        assertEquals(2.0 / 3, s.agreementShare(), 1e-9);
        assertEquals(1.0, s.spearman(), 1e-9);
        assertEquals(2, s.slowdowns());
        assertEquals(1, s.clearSlowdowns());
        assertEquals(1, s.notUsed());
    }
}
