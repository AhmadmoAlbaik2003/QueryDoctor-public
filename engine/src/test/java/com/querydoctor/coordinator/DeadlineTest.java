package com.querydoctor.coordinator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStage;
import com.querydoctor.model.analysis.AnalysisStatus;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The Coordinator enforces the deadline itself, also where no database call would notice it. */
class DeadlineTest {

    @Test
    void timeThatRunsOutBeforeAnyDatabaseCallFailsTheRequest() {
        AnalysisOptions d = AnalysisOptions.DEFAULTS;
        AnalysisOptions options = new AnalysisOptions(d.beamWidth(), d.maxKeyColumns(), d.plannerCallBudget(),
                d.noiseThreshold(), d.minRows(), d.sortLimitFactor(), Duration.ofSeconds(1));
        AnalysisRequest request = new AnalysisRequest(
                "r", "SELECT a FROM t LIMIT 1", List.of(), "p", 1, Optional.empty(), options);
        List<AnalysisStage> seen = new ArrayList<>();
        AnalysisControl slow = new AnalysisControl(stage -> {
            seen.add(stage);
            sleep(1_100);
        });

        AnalysisReport report = new AnalysisCoordinator().analyze(
                request, new ConnectionProfile("p", "localhost", 1, "d", "u", "", "public"), slow);

        assertEquals(AnalysisStatus.FAILED, report.status());
        assertTrue(report.problem().orElseThrow().message().contains("longer than allowed"));
        assertEquals(List.of(AnalysisStage.VALIDATE), seen);
        assertEquals(List.of(), report.findings());
    }

    static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
