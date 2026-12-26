package com.querydoctor.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.querydoctor.coordinator.AnalysisControl;
import com.querydoctor.coordinator.AnalysisCoordinator;
import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.db.DatabaseException;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.benchmark.BenchmarkReport;
import com.querydoctor.model.benchmark.BenchmarkRequest;
import com.querydoctor.model.schema.DatabaseInfo;
import java.io.PrintStream;

/** The methods that the extension can call once the versions are known to match (engine/PROTOCOL.md). */
final class EngineMethods {

    private final AnalysisCoordinator coordinator = new AnalysisCoordinator();
    private final ActiveRequests requests;
    private final MessageWriter writer;
    private final PrintStream log;

    EngineMethods(ActiveRequests requests, MessageWriter writer, PrintStream log) {
        this.requests = requests;
        this.writer = writer;
        this.log = log;
    }

    /** Checks the parameters and starts the work on a thread of its own. */
    void start(JsonNode id, String method, JsonNode params) throws RpcException {
        switch (method) {
            case "connection/test" -> {
                ConnectionProfile profile = Params.profile(params);
                requests.start(id, control -> connectionTest(profile), stage -> { });
            }
            case "analysis/run" -> {
                AnalysisRequest request = Params.analysisRequest(params);
                ConnectionProfile profile = Params.profile(params);
                requests.start(id, control -> analysis(request, profile, control),
                        stage -> writer.stage(request, stage));
            }
            case "benchmark/run" -> {
                BenchmarkRequest request = Params.benchmarkRequest(params);
                ConnectionProfile profile = Params.profile(params);
                requests.start(id, control -> benchmark(request, profile, control),
                        stage -> writer.stage(request.analysis(), stage));
            }
            default -> throw new RpcException(RpcException.METHOD_NOT_FOUND, "Unknown method.");
        }
    }

    /** Opens the profile once and tells what is there (FR-02). */
    private JsonNode connectionTest(ConnectionProfile profile) throws RpcException {
        long start = System.nanoTime();
        try {
            DatabaseInfo database = coordinator.testConnection(profile);
            log("connection/test", "OK", start, "");
            return ReportJson.database(database);
        } catch (DatabaseException e) {
            log("connection/test", e.kind().name(), start, "");
            throw new RpcException(RpcException.NO_CONNECTION, e.getMessage());
        }
    }

    private JsonNode analysis(AnalysisRequest request, ConnectionProfile profile, AnalysisControl control) {
        long start = System.nanoTime();
        AnalysisReport report = coordinator.analyze(request, profile, control);
        StringBuilder stages = new StringBuilder();
        report.metrics().stageTimes().forEach(
                (stage, time) -> stages.append(' ').append(stage).append('=').append(time.toMillis()));
        log("analysis/run", report.status().name(), start, stages.toString());
        return ReportJson.report(report);
    }

    private JsonNode benchmark(BenchmarkRequest request, ConnectionProfile profile, AnalysisControl control) {
        long start = System.nanoTime();
        String requestId = request.analysis().requestId();
        BenchmarkReport report = coordinator.benchmark(request, profile, control,
                (done, total) -> writer.run(requestId, done, total));
        log("benchmark/run", report.status().name(), start, " results=" + report.results().size());
        return ReportJson.benchmark(report);
    }

    private void log(String method, String outcome, long start, String details) {
        log.println(method + " " + outcome + " " + (System.nanoTime() - start) / 1_000_000 + " ms" + details);
    }
}
