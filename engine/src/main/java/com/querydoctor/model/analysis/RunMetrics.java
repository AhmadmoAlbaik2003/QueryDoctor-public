package com.querydoctor.model.analysis;

import java.time.Duration;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * How much work one analysis was (NFR-01).
 *
 * @param stageTimes   time of every stage that was entered
 * @param plannerCalls statements sent to the planner, trials included
 */
public record RunMetrics(Map<AnalysisStage, Duration> stageTimes, int plannerCalls) {

    public RunMetrics {
        Map<AnalysisStage, Duration> ordered = new EnumMap<>(AnalysisStage.class);
        ordered.putAll(stageTimes);
        stageTimes = Collections.unmodifiableMap(ordered);
    }
}
