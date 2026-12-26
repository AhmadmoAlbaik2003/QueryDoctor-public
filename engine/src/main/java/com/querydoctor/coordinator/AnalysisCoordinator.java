package com.querydoctor.coordinator;

import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.db.DatabaseException;
import com.querydoctor.db.DatabaseSession;
import com.querydoctor.db.SessionManager;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.benchmark.BenchmarkReport;
import com.querydoctor.model.benchmark.BenchmarkRequest;
import com.querydoctor.model.schema.DatabaseInfo;
import java.time.Duration;

/**
 * The Coordinator of Figure 3.8 and the only way into the engine: every request of the extension
 * or the command line comes here and ends with exactly one report. {@link AnalysisRun} holds the
 * steps of an analysis, {@link BenchmarkFlow} those of a benchmark.
 */
public final class AnalysisCoordinator {

    private static final Duration CONNECTION_TEST_TIME = Duration.ofSeconds(10);

    /** Told the timed runs of a benchmark done so far and the total, over all indexes. */
    public interface RunProgress {
        void runs(int done, int total);
    }

    /** Opens the profile once and tells what is there (FR-02). */
    public DatabaseInfo testConnection(ConnectionProfile profile) throws DatabaseException {
        try (DatabaseSession session = new SessionManager().open(profile, CONNECTION_TEST_TIME)) {
            return info(session);
        }
    }

    /** Never throws: every failure becomes a report with the matching status. */
    public AnalysisReport analyze(AnalysisRequest request, ConnectionProfile profile, AnalysisControl control) {
        return new AnalysisRun(request, profile, control).report();
    }

    /** Measures recommended indexes as real indexes on a benchmark database (UC-06). Never throws. */
    public BenchmarkReport benchmark(BenchmarkRequest request, ConnectionProfile profile, AnalysisControl control,
            RunProgress progress) {
        return new BenchmarkFlow(this).run(request, profile, control, progress);
    }

    static DatabaseInfo info(DatabaseSession session) {
        return new DatabaseInfo(session.serverVersion(), session.hypoPg().map(DatabaseSession.HypoPg::version));
    }
}
