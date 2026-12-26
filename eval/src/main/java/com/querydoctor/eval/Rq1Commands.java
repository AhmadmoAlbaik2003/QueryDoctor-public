package com.querydoctor.eval;

import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.eval.FindingsCollector.Mode;
import com.querydoctor.eval.FindingsCollector.Row;
import com.querydoctor.eval.Rq1Scorer.Agreement;
import com.querydoctor.eval.Rq1Scorer.Score;
import com.querydoctor.eval.Rq1Scorer.Silence;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/** RQ1: collects what the rules find and scores it against the label sheets. */
final class Rq1Commands {

    private Rq1Commands() {
    }

    static int collect(Options options, String password, PrintStream out)
            throws IOException {
        ConnectionProfile profile = options.profile(password);
        List<Path> files = FindingsCollector.statements(Path.of(options.required("--statements")));
        List<Row> rows = new FindingsCollector().collect(files, profile);
        Path file = Path.of(options.required("--out"));
        FindingsCollector.write(file, rows);
        long problems = rows.stream().filter(r -> !usable(r)).count();
        out.printf(Locale.ROOT, "%d statements, %d results, %d not usable: %s%n", files.size(), rows.size(),
                problems, file);
        rows.stream().filter(r -> !usable(r))
                .forEach(r -> out.println("  " + r.statement() + " " + r.mode() + " " + r.status()));
        return problems == 0 ? 0 : 1;
    }

    static int score(Options options, PrintStream out, PrintStream err)
            throws IOException {
        Path findings = Path.of(options.required("--findings"));
        List<String> sheets = options.all("--labels");
        if (sheets.isEmpty() || sheets.size() > 2) {
            throw new IllegalArgumentException("Give one or two label sheets after --labels.");
        }
        Path dir = Path.of(options.required("--out"));
        List<Row> rows = FindingsCollector.read(findings);
        List<Labels> labels = new ArrayList<>();
        for (String sheet : sheets) {
            labels.add(Labels.read(Path.of(sheet)));
        }
        Optional<Labels> agreed = options.has("--agreed")
                ? Optional.of(Labels.read(Path.of(options.required("--agreed")))) : Optional.empty();

        Labels reference = agreed.orElse(labels.get(0));
        try {
            if (labels.size() == 2 && !agreement(labels.get(0), labels.get(1), agreed.isPresent(), dir, out, err)) {
                return 1;
            }
            rules(reference, rows, dir, out);
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage()); // A data problem, not wrong usage.
        }
        return 0;
    }

    /** @return false when the sheets differ and the differences are not settled yet */
    private static boolean agreement(Labels first, Labels second, boolean settled, Path dir, PrintStream out,
            PrintStream err) throws IOException {
        List<Agreement> agreement = Rq1Scorer.agreement(first, second);
        List<List<?>> lines = new ArrayList<>();
        agreement.forEach(a -> lines.add(List.of(a.column(), a.n(), a.observed(), a.expected(), a.kappa())));
        Csv.write(dir.resolve("rq1-agreement.csv"),
                List.of("column", "cells", "observed", "expected", "kappa"), lines);
        out.println("Agreement between " + first.name() + " and " + second.name());
        agreement.forEach(a -> out.printf(Locale.ROOT, "  %-28s kappa %s, agree %.0f%%%n", a.column(),
                Csv.shown(a.kappa()), 100 * a.observed()));

        List<List<String>> differ = Rq1Scorer.disagreements(first, second);
        if (!differ.isEmpty() && !settled) {
            Path file = dir.resolve("rq1-disagreements.csv");
            Csv.write(file, List.of("statement", "column", first.name(), second.name()),
                    new ArrayList<>(differ));
            err.println(differ.size() + " cells differ, see " + file + ". Settle them in an agreed sheet "
                    + "and score again with --agreed.");
            return false;
        }
        return true;
    }

    private static void rules(Labels reference, List<Row> rows, Path dir, PrintStream out) throws IOException {
        List<List<?>> scoreLines = new ArrayList<>();
        List<List<?>> silenceLines = new ArrayList<>();
        for (Mode mode : Mode.values()) {
            Map<String, Set<String>> found = new TreeMap<>();
            rows.stream().filter(r -> r.mode() == mode).forEach(r -> found.put(r.statement(), r.rules()));
            if (found.isEmpty()) {
                continue;
            }
            List<Score> scores = Rq1Scorer.score(reference, found);
            Silence silence = Rq1Scorer.silence(reference, found);
            out.println();
            out.println("Rules against " + reference.name() + ", " + mode.name().toLowerCase(Locale.ROOT)
                    + " plans");
            out.println("  rule                      TP  FP  FN  TN  precision  recall  F1");
            for (Score s : scores) {
                scoreLines.add(List.of(mode, s.rule(), s.tp(), s.fp(), s.fn(), s.tn(),
                        s.precision(), s.recall(), s.f1()));
                out.printf(Locale.ROOT, "  %-24s %3d %3d %3d %3d  %9s  %6s  %s%n", s.rule(), s.tp(), s.fp(),
                        s.fn(), s.tn(), Csv.shown(s.precision()), Csv.shown(s.recall()), Csv.shown(s.f1()));
            }
            silenceLines.add(List.of(mode, silence.problemFree(), silence.silent(), silence.share()));
            out.printf(Locale.ROOT, "  Problem-free statements with no finding: %d of %d%n",
                    silence.silent(), silence.problemFree());
        }
        Csv.write(dir.resolve("rq1-scores.csv"),
                List.of("mode", "rule", "tp", "fp", "fn", "tn", "precision", "recall", "f1"), scoreLines);
        Csv.write(dir.resolve("rq1-silence.csv"),
                List.of("mode", "problem_free", "silent", "share"), silenceLines);
    }

    private static boolean usable(Row row) {
        return row.status().equals("COMPLETED") || row.status().equals("PARTIAL");
    }
}
