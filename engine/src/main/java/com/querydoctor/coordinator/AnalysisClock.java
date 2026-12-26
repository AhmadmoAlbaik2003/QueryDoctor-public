package com.querydoctor.coordinator;

import com.querydoctor.db.DatabaseException;
import com.querydoctor.model.analysis.AnalysisStage;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;

/** Watches the time of one analysis: which stage runs, how long each took, and when the time is up. */
final class AnalysisClock {

    private final AnalysisControl control;
    private final long end;
    private final Map<AnalysisStage, Duration> stageTimes = new EnumMap<>(AnalysisStage.class);
    private AnalysisStage stage;
    private long stageStart;

    AnalysisClock(Duration timeLimit, AnalysisControl control) {
        this.end = System.nanoTime() + timeLimit.toNanos();
        this.control = control;
    }

    Duration timeLeft() {
        return Duration.ofNanos(end - System.nanoTime());
    }

    void enter(AnalysisStage next) throws DatabaseException {
        endStage();
        throwIfOver();
        control.enter(next);
        stage = next;
        stageStart = System.nanoTime();
    }

    /** Also ends a request whose time runs out where no database call would notice it. */
    void throwIfOver() throws DatabaseException {
        control.throwIfCancelled();
        if (System.nanoTime() - end >= 0) {
            throw DatabaseException.timeout();
        }
    }

    private void endStage() {
        if (stage != null) {
            stageTimes.put(stage, Duration.ofNanos(System.nanoTime() - stageStart));
            stage = null;
        }
    }

    /** Ends the last stage. */
    Map<AnalysisStage, Duration> stop() {
        endStage();
        return stageTimes;
    }
}
