package com.querydoctor.eval;

import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.model.benchmark.BenchmarkRequest;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** RQ3: measures the recommended indexes as real indexes and prints the summary. */
final class Rq3Command {

    private Rq3Command() {
    }

    static int run(Options options, String password, PrintStream out) throws IOException {
        ConnectionProfile profile = options.profile(password);
        List<Path> files = FindingsCollector.statements(Path.of(options.required("--statements")));
        String benchmarkId = options.required("--benchmark");
        Path dir = Path.of(options.required("--out"));
        int runs = Integer.parseInt(options.one("--runs", String.valueOf(BenchmarkRequest.DEFAULT_RUNS)));
        Rq3Runner runner = new Rq3Runner(runs);
        runner.run(files, profile, benchmarkId, out);
        Csv.write(dir.resolve("rq3-results.csv"), Rq3Runner.Result.HEADER,
                runner.results().stream().<List<?>>map(Rq3Runner.Result::line).toList());
        Rq3Runner.Summary s = Rq3Runner.summarize(runner.results());
        Csv.write(dir.resolve("rq3-summary.csv"), Rq3Runner.Summary.HEADER, List.of(s.line()));
        out.printf(Locale.ROOT, "%d indexes measured, %d with a HypoPG prediction%n", s.measured(), s.withPrediction());
        out.printf(Locale.ROOT, "Direction agrees: %d of %d (%s)%n", s.agree(), s.withPrediction(),
                Csv.shown(s.agreementShare()));
        out.printf(Locale.ROOT, "Spearman rank correlation: %s%n", Csv.shown(s.spearman()));
        out.printf(Locale.ROOT, "Slowdowns: %d (clear: %d); real index not used: %d%n", s.slowdowns(),
                s.clearSlowdowns(), s.notUsed());
        runner.problems().forEach(p -> out.println("problem " + p.statement() + " " + p.status() + ": " + p.message()));
        return runner.problems().isEmpty() ? 0 : 1;
    }
}
