package com.querydoctor.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.querydoctor.eval.Rq2Runner.Method;
import com.querydoctor.eval.Rq2Runner.Result;
import com.querydoctor.eval.Rq2Runner.Summary;
import java.util.List;
import org.junit.jupiter.api.Test;

class Rq2SummaryTest {

    private static Result result(String statement, Method method, int beta, int budget, int calls, double share) {
        return new Result(statement, method, beta, budget, 3, 10, 3, calls, 0, 0, 0.5, "t (a)", share, 1, 2);
    }

    @Test
    void groupsByMethodAndSettingAndIgnoresStatementsWithoutGain() {
        List<Summary> summary = Rq2Runner.summarize(List.of(
                result("S1", Method.FULL, 0, 0, 17, Double.NaN),
                result("S2", Method.FULL, 0, 0, 7, Double.NaN),
                result("S1", Method.BEAM, 4, 3, 5, 1.0),
                result("S2", Method.BEAM, 4, 3, 5, 0.9),
                result("S3", Method.BEAM, 4, 3, 5, Double.NaN)));
        assertEquals(2, summary.size());
        Summary full = summary.get(0);
        assertEquals(Method.FULL, full.method());
        assertEquals(12.0, full.meanPlannerCalls());
        assertEquals(0, full.withGain());
        Summary beam = summary.get(1);
        assertEquals(3, beam.statements());
        assertEquals(2, beam.withGain());
        assertEquals(0.95, beam.meanShare(), 1e-9);
        assertEquals(0.9, beam.minShare(), 1e-9);
        assertEquals(1, beam.nearlyAll());
    }
}
