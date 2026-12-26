package com.querydoctor.model.benchmark;

import com.querydoctor.model.index.IndexCandidate;
import java.util.List;

/**
 * One candidate built as a real index on a benchmark database and timed without and with it (E3).
 *
 * @param costWithout planner cost of the statement without the index
 * @param costWith    planner cost with the real index
 * @param indexUsed   whether the plan with the real index uses it
 * @param sizeBytes   size of the built index
 * @param rows        rows the statement returned, equal in every run
 */
public record BenchmarkMeasurement(
        IndexCandidate candidate,
        Timing without,
        Timing with,
        double costWithout,
        double costWith,
        boolean indexUsed,
        long sizeBytes,
        long rows) {

    /** Relative change of the median time, (m0 - m1) / m0, so 0.9 means 90% faster and below 0 slower. */
    public double measuredReduction() {
        double before = without.medianMillis();
        return before <= 0 ? 0 : (before - with.medianMillis()) / before;
    }

    /** The middle halves of the two timings do not overlap. */
    public boolean separated() {
        return with.upperQuartileMillis() < without.lowerQuartileMillis()
                || with.lowerQuartileMillis() > without.upperQuartileMillis();
    }

    /**
     * Run times of one statement in one state, in milliseconds (Section 3.10.2). Quartiles use linear
     * interpolation between the sorted times, so the median of an even count is the mean of the middle two.
     */
    public record Timing(int runs, double medianMillis, double lowerQuartileMillis, double upperQuartileMillis) {

        public static Timing of(List<Double> millis) {
            if (millis.isEmpty()) {
                throw new IllegalArgumentException("a timing needs at least one run");
            }
            double[] sorted = millis.stream().mapToDouble(Double::doubleValue).sorted().toArray();
            return new Timing(sorted.length, quantile(sorted, 0.5), quantile(sorted, 0.25), quantile(sorted, 0.75));
        }

        /** Interquartile range: the spread of the middle half of the runs. */
        public double iqrMillis() {
            return upperQuartileMillis - lowerQuartileMillis;
        }

        private static double quantile(double[] sorted, double p) {
            double position = (sorted.length - 1) * p;
            int below = (int) Math.floor(position);
            int above = Math.min(below + 1, sorted.length - 1);
            return sorted[below] + (position - below) * (sorted[above] - sorted[below]);
        }
    }
}
