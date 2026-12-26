package com.querydoctor.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.eval.Rq1Scorer.Agreement;
import com.querydoctor.eval.Rq1Scorer.Score;
import com.querydoctor.eval.Rq1Scorer.Silence;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Rq1ScorerTest {

    private static final String HEADER = "id,full_scan_few_rows,sort_for_limit,estimate_gap,many_join_lookups,"
            + "bitmap_scan_could_be_better,limit_without_order,missing_join_condition,not_equal_condition,notes\n";

    @TempDir
    Path dir;

    private Path sheet(String name, String rows) throws IOException {
        return Files.writeString(dir.resolve(name), HEADER + rows);
    }

    @Test
    void kappaOfAKnownExample() {
        Agreement a = Rq1Scorer.kappa("x", List.of(true, true, false, false), List.of(true, false, false, false));
        assertEquals(0.75, a.observed(), 1e-9);
        assertEquals(0.5, a.expected(), 1e-9);
        assertEquals(0.5, a.kappa(), 1e-9);
        assertEquals(1.0, Rq1Scorer.kappa("x", List.of(true, false), List.of(true, false)).kappa(), 1e-9);
        assertTrue(Double.isNaN(Rq1Scorer.kappa("x", List.of(false, false), List.of(false, false)).kappa()),
                "kappa is not defined when both always say no");
    }

    @Test
    void scoresEachRuleAndSilence() throws IOException {
        Labels reference = Labels.read(sheet("ref.csv", """
                S1,1,0,0,0,0,0,0,0,
                S2,1,1,0,0,0,0,0,0,
                S3,0,0,0,0,0,0,0,0,
                S4,0,0,0,0,0,0,0,0,
                """));
        Map<String, Set<String>> found = Map.of(
                "S1", Set.of("SeqScanSelectiveFilter"),
                "S2", Set.of("SortUnderLimit"),
                "S3", Set.of(),
                "S4", Set.of("SeqScanSelectiveFilter"));
        List<Score> scores = Rq1Scorer.score(reference, found);
        Score scan = scores.get(0);
        assertEquals(List.of(1, 1, 1, 1), List.of(scan.tp(), scan.fp(), scan.fn(), scan.tn()));
        assertEquals(0.5, scan.precision(), 1e-9);
        assertEquals(0.5, scan.recall(), 1e-9);
        Score sort = scores.get(1);
        assertEquals(1.0, sort.f1(), 1e-9);
        assertTrue(Double.isNaN(scores.get(2).precision()), "a rule that never fires has no precision");
        Score all = scores.get(scores.size() - 1);
        assertEquals("all", all.rule());
        assertEquals(List.of(2, 1, 1, 28), List.of(all.tp(), all.fp(), all.fn(), all.tn()));
        Silence silence = Rq1Scorer.silence(reference, found);
        assertEquals(2, silence.problemFree());
        assertEquals(1, silence.silent());
    }

    @Test
    void differentStatementsAreRefused() throws IOException {
        Labels reference = Labels.read(sheet("ref.csv", "S1,0,0,0,0,0,0,0,0,\n"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Rq1Scorer.score(reference, Map.of("S2", Set.of())));
        assertTrue(e.getMessage().contains("[S1]") && e.getMessage().contains("[S2]"));
    }

    @Test
    void readsWhatASpreadsheetSaves() throws IOException {
        Path file = Files.writeString(dir.resolve("excel.csv"), "\uFEFF" + HEADER.replace(',', ';')
                + "S1;1;0;0;0;0;0;0; 1 ;\"unsure; check, again \"\"later\"\"\"\r\n\r\n");
        Labels labels = Labels.read(file);
        assertEquals(List.of("SeqScanSelectiveFilter", "NotEqualCondition"), labels.rules("S1"));
    }

    @Test
    void namesTheBadCell() throws IOException {
        IOException empty = assertThrows(IOException.class, () -> Labels.read(sheet("a.csv", "S7,1,0,,0,0,0,0,0,\n")));
        assertTrue(empty.getMessage().contains("S7") && empty.getMessage().contains("estimate_gap"));
        IOException word = assertThrows(IOException.class,
                () -> Labels.read(sheet("b.csv", "S7,yes,0,0,0,0,0,0,0,\n")));
        assertTrue(word.getMessage().contains("'yes'"));
        IOException twice = assertThrows(IOException.class,
                () -> Labels.read(sheet("c.csv", "S1,0,0,0,0,0,0,0,0,\nS1,0,0,0,0,0,0,0,0,\n")));
        assertTrue(twice.getMessage().contains("twice"));
        Path noColumn = Files.writeString(dir.resolve("d.csv"), "id,full_scan_few_rows\nS1,0\n");
        assertTrue(assertThrows(IOException.class, () -> Labels.read(noColumn)).getMessage()
                .contains("sort_for_limit"));
    }

    @Test
    void findingsRoundTrip() throws IOException {
        Path file = dir.resolve("f.csv");
        List<FindingsCollector.Row> rows = List.of(
                new FindingsCollector.Row("S1", FindingsCollector.Mode.ESTIMATED, "COMPLETED",
                        new TreeSet<>(Set.of("SortUnderLimit", "SeqScanSelectiveFilter"))),
                new FindingsCollector.Row("S1", FindingsCollector.Mode.MEASURED, "PARTIAL", new TreeSet<>()));
        FindingsCollector.write(file, rows);
        assertEquals(rows, FindingsCollector.read(file));
    }

    @Test
    void scoreCommandStopsAtDisagreementsAndUsesTheAgreedSheet() throws IOException {
        Path findings = dir.resolve("findings.csv");
        FindingsCollector.write(findings, List.of(
                new FindingsCollector.Row("S1", FindingsCollector.Mode.ESTIMATED, "COMPLETED",
                        new TreeSet<>(Set.of("SeqScanSelectiveFilter"))),
                new FindingsCollector.Row("S2", FindingsCollector.Mode.ESTIMATED, "COMPLETED", new TreeSet<>())));
        Path a = sheet("a.csv", "S1,1,0,0,0,0,0,0,0,\nS2,0,0,0,0,0,0,0,0,\n");
        Path b = sheet("b.csv", "S1,1,0,0,0,0,0,0,0,\nS2,1,0,0,0,0,0,0,0,\n");
        Path out = dir.resolve("out");
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        String[] args = {"rq1-score", "--findings", findings.toString(), "--labels", a.toString(), b.toString(),
            "--out", out.toString()};

        assertEquals(1, EvalMain.run(args, null, print(text), print(errors)));
        assertTrue(errors.toString(StandardCharsets.UTF_8).contains("1 cells differ"));
        assertEquals(List.of("statement,column,a.csv,b.csv", "S2,full_scan_few_rows,0,1"),
                Files.readAllLines(out.resolve("rq1-disagreements.csv")));

        String[] agreed = {"rq1-score", "--findings", findings.toString(), "--labels", a.toString(), b.toString(),
            "--agreed", a.toString(), "--out", out.toString()};
        assertEquals(0, EvalMain.run(agreed, null, print(text), print(errors)));
        List<String> scores = Files.readAllLines(out.resolve("rq1-scores.csv"));
        assertEquals("ESTIMATED,SeqScanSelectiveFilter,1,0,0,1,1.0000,1.0000,1.0000", scores.get(1));
        assertEquals("ESTIMATED,1,1,1.0000", Files.readAllLines(out.resolve("rq1-silence.csv")).get(1));
        assertTrue(Files.readAllLines(out.resolve("rq1-agreement.csv")).get(1).startsWith("full_scan_few_rows,2,"));
    }

    @Test
    void aFieldWithSeveralLinesSurvivesWritingAndReading(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("lines.csv");
        List<List<?>> rows = List.of(List.of("a\nb\nc", "x,y"));
        Csv.write(file, List.of("one", "two"), rows);
        assertEquals(List.of(List.of("one", "two"), List.of("a\nb\nc", "x,y")), Csv.read(file));
    }

    @Test
    void wrongUsage() {
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        assertEquals(2, EvalMain.run(new String[] {"rq9"}, null, print(new ByteArrayOutputStream()), print(errors)));
        assertEquals(2, EvalMain.run(new String[] {"rq1-score", "--findings", "x", "--out"}, null,
                print(new ByteArrayOutputStream()), print(errors)));
    }

    private static PrintStream print(ByteArrayOutputStream bytes) {
        return new PrintStream(bytes, true, StandardCharsets.UTF_8);
    }
}
