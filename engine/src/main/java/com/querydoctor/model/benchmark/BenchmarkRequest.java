package com.querydoctor.model.benchmark;

import com.querydoctor.model.analysis.AnalysisRequest;
import java.time.Duration;
import java.util.List;

/**
 * Measure recommended indexes as real indexes on a benchmark database (FR-10).
 *
 * @param analysis    the statement, analyzed on the benchmark database first
 * @param benchmarkId must match the mark on the benchmark database
 * @param runs        timed runs in each state
 * @param warmups     untimed runs in each state before the timed ones
 * @param keys        the recommendations to measure, as in {@code orders (a, b DESC)} or {@code (a, b DESC)};
 *                    empty to measure every tested recommendation
 * @param deadline    time allowed for the whole benchmark, analysis included
 */
public record BenchmarkRequest(
        AnalysisRequest analysis, String benchmarkId, int runs, int warmups, List<String> keys, Duration deadline) {

    public static final int DEFAULT_RUNS = 30;
    public static final int DEFAULT_WARMUPS = 3;
    public static final Duration DEFAULT_DEADLINE = Duration.ofMinutes(10);

    public BenchmarkRequest {
        keys = List.copyOf(keys);
        if (runs < 1 || warmups < 0) {
            throw new IllegalArgumentException("runs are out of range");
        }
    }
}
