package com.querydoctor.cli;

import com.querydoctor.coordinator.AnalysisControl;
import com.querydoctor.coordinator.AnalysisCoordinator;
import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.benchmark.BenchmarkReport;
import com.querydoctor.model.benchmark.BenchmarkRequest;
import com.querydoctor.rpc.JsonRpcServer;
import java.io.PrintStream;
import java.util.Optional;
import java.util.logging.LogManager;

/** Analyzes one SQL file from the command line, or serves the VS Code extension. */
public final class Main {

    static final String PASSWORD_VARIABLE = "QUERYDOCTOR_PASSWORD";

    private static final int USAGE_ERROR = 2;

    private Main() {
    }

    public static void main(String[] args) {
        // Libraries must not log, because their messages can repeat SQL and connection details.
        LogManager.getLogManager().reset();
        if (args.length == 1 && args[0].equals("--stdio")) {
            PrintStream protocol = System.out;
            System.setOut(System.err); // Nothing else may write between the messages.
            String version = Main.class.getPackage().getImplementationVersion();
            System.exit(new JsonRpcServer(
                    System.in, protocol, System.err, version == null ? "development" : version).run());
        }
        System.exit(run(args, System.getenv(PASSWORD_VARIABLE), System.out, System.err));
    }

    /** @param password {@code null} to ask for it */
    static int run(String[] args, String password, PrintStream out, PrintStream err) {
        AnalysisRequest request;
        Optional<BenchmarkRequest> benchmark;
        ConnectionProfile profile;
        try {
            CommandLine line = CommandLine.parse(args);
            request = line.analysis();
            benchmark = line.benchmark(request);
            profile = line.profile(password);
        } catch (IllegalArgumentException e) {
            err.println(e.getMessage());
            err.println();
            err.print(CommandLine.USAGE);
            return USAGE_ERROR;
        }
        AnalysisControl control = new AnalysisControl(stage -> { });
        if (benchmark.isPresent()) {
            BenchmarkReport report = new AnalysisCoordinator().benchmark(benchmark.get(), profile, control,
                    (done, total) -> { });
            out.print(ReportFormatter.format(report));
            return exitCode(report.status());
        }
        AnalysisReport report = new AnalysisCoordinator().analyze(request, profile, control);
        out.print(ReportFormatter.format(report));
        return exitCode(report.status());
    }

    static int exitCode(AnalysisStatus status) {
        return switch (status) {
            case COMPLETED, PARTIAL -> 0;
            default -> 1;
        };
    }
}
