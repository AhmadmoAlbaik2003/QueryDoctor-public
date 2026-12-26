package com.querydoctor.model.analysis;

import java.time.Duration;

/**
 * Search limits and thresholds of one request.
 *
 * @param beamWidth         β in Listing 3.2
 * @param maxKeyColumns     L in Listing 3.2
 * @param plannerCallBudget P in Listing 3.2: candidates that may be tested
 * @param noiseThreshold    ε in Section 3.7.4: a smaller gain counts as no shown benefit
 * @param minRows           MIN_ROWS in Listing 3.1: what counts as many rows
 * @param sortLimitFactor   k in Listing 3.1
 * @param deadline          time allowed for the whole request
 */
public record AnalysisOptions(
        int beamWidth,
        int maxKeyColumns,
        int plannerCallBudget,
        double noiseThreshold,
        long minRows,
        int sortLimitFactor,
        Duration deadline) {

    public static final AnalysisOptions DEFAULTS =
            new AnalysisOptions(4, 3, 3, 0.02, 1_000, 10, Duration.ofSeconds(30));

    public AnalysisOptions {
        if (beamWidth < 1 || maxKeyColumns < 1 || plannerCallBudget < 0) {
            throw new IllegalArgumentException("search limits are out of range");
        }
    }

    public AnalysisOptions withDeadline(Duration time) {
        return new AnalysisOptions(
                beamWidth, maxKeyColumns, plannerCallBudget, noiseThreshold, minRows, sortLimitFactor, time);
    }
}
