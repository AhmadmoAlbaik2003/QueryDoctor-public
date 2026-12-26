package com.querydoctor.eval;

import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.db.DatabaseException;
import com.querydoctor.model.benchmark.BenchmarkRequest;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Compares QueryDoctor with index_advisor and Dexter and prints the summary. */
final class CompareCommand {

    private CompareCommand() {
    }

    static int run(Options options, String password, PrintStream out) throws IOException {
        ConnectionProfile profile = options.profile(password);
        List<Path> files = FindingsCollector.statements(Path.of(options.required("--statements")));
        String benchmarkId = options.required("--benchmark");
        Path dir = Path.of(options.required("--out"));
        int runs = Integer.parseInt(options.one("--runs", String.valueOf(BenchmarkRequest.DEFAULT_RUNS)));
        Map<String, Map<String, Advice>> advice = Advice.read(Path.of(options.required("--advice")));
        CompareRunner runner = new CompareRunner();
        try {
            runner.run(files, advice, profile, benchmarkId, runs, out);
        } catch (DatabaseException e) {
            throw new IOException(e.getMessage(), e);
        }
        List<CompareRunner.Summary> summary = CompareRunner.summarize(runner.results());
        List<CompareRunner.Duel> duels = CompareRunner.duels(runner.results());
        Csv.write(dir.resolve("compare-results.csv"), CompareRunner.Result.HEADER,
                runner.results().stream().<List<?>>map(CompareRunner.Result::line).toList());
        Csv.write(dir.resolve("compare-summary.csv"), CompareRunner.Summary.HEADER,
                summary.stream().<List<?>>map(CompareRunner.Summary::line).toList());
        out.println("tool             n answered with advice estimated  share share>=0.95  measured  median  indexes       MB"
                + " slower clearly");
        summary.forEach(s -> out.println(CompareRunner.shown(s)));
        if (runs > 0) {
            Csv.write(dir.resolve("compare-duels.csv"), CompareRunner.Duel.HEADER,
                    duels.stream().<List<?>>map(CompareRunner.Duel::line).toList());
            duels.forEach(d -> out.println("QueryDoctor against " + d.rival() + ": " + d.better() + " better, " + d.equal()
                    + " equal, " + d.worse() + " worse"));
        }
        return 0;
    }
}
