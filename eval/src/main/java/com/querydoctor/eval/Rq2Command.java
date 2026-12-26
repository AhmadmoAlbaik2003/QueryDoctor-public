package com.querydoctor.eval;

import com.querydoctor.db.ConnectionProfile;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** RQ2: compares the beam search with the references and prints the summary. */
final class Rq2Command {

    private Rq2Command() {
    }

    static int run(Options options, String password, PrintStream out) throws IOException {
        ConnectionProfile profile = options.profile(password);
        List<Path> files = FindingsCollector.statements(Path.of(options.required("--statements")));
        Path dir = Path.of(options.required("--out"));
        Rq2Runner runner = new Rq2Runner();
        runner.run(files, profile);
        Csv.write(dir.resolve("rq2-results.csv"), Rq2Runner.Result.HEADER,
                runner.results().stream().<List<?>>map(Rq2Runner.Result::line).toList());
        List<Rq2Runner.Summary> summary = Rq2Runner.summarize(runner.results());
        Csv.write(dir.resolve("rq2-summary.csv"), Rq2Runner.Summary.HEADER,
                summary.stream().<List<?>>map(Rq2Runner.Summary::line).toList());
        out.println("method  beta  P  statements  with gain  mean share  min share  share>=0.95"
                + "  planner calls  test ms");
        for (Rq2Runner.Summary s : summary) {
            out.printf(Locale.ROOT, "%-6s %5s %2s %11d %10d %11s %10s %12d %14.1f %8.1f%n", s.method(),
                    s.beamWidth() == 0 ? "-" : s.beamWidth(), s.budget() == 0 ? "-" : s.budget(), s.statements(),
                    s.withGain(), Csv.shown(s.meanShare()), Csv.shown(s.minShare()), s.nearlyAll(), s.meanPlannerCalls(),
                    s.meanTestMillis());
        }
        runner.skipped().forEach(s -> out.println("skipped " + s.statement() + ": " + s.reason()));
        return runner.skipped().isEmpty() ? 0 : 1;
    }
}
