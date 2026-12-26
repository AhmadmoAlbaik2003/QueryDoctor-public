package com.querydoctor.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Wrong options and files of the evaluation program. Nothing here reaches a database: port 1 refuses. */
class EvalMainTest {

    @TempDir
    Path dir;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @BeforeEach
    void oneStatement() throws IOException {
        Files.createDirectories(dir.resolve("sql"));
        Files.createDirectories(dir.resolve("empty"));
        Files.writeString(dir.resolve("sql/S1.sql"), "SELECT id FROM t WHERE a <> 1");
    }

    /** DIR stands for the folder of the test. */
    private int run(String command, String password) {
        String[] args = command.isEmpty() ? new String[0] : command.replace("DIR", dir.toString()).split(" ");
        return EvalMain.run(args, password, new PrintStream(out), new PrintStream(err));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "'' | A command is missing",
            "rq9 | Unknown command",
            "rq2 stray | Unexpected value",
            "rq2 --database d --user u --out DIR/x | --statements is required",
            "rq2 --statements DIR/sql --user u --out DIR/x | --database is required",
            "rq2 --statements DIR/sql --database d --out DIR/x | --user is required",
            "rq2 --statements DIR/sql --database d --user | --user is required",
            "rq2 --statements a b --database d --user u --out DIR/x | takes one value",
            "rq2 --user u --user v | only once",
            "rq2 --statements DIR/sql --database d --user u --port none --out DIR/x | none",
            "rq3 --statements DIR/sql --database d --user u --out DIR/x | --benchmark is required",
            "rq3 --statements DIR/sql --database d --user u --benchmark b --run 5 --out DIR/x | Unknown option: --run",
            "compare --statements DIR/sql --database d --user u --benchmark b --out DIR/x | --advice is required",
            "tpch-load --database d --user u --scale 0 | --scale must be above 0",
            "rq1-score --findings f --out DIR/x | one or two label sheets",
            "rq1-score --findings f --labels a b c --out DIR/x | one or two label sheets"})
    void wrongUsageIsExplained(String command, String expected) {
        assertEquals(2, run(command, "x"), err.toString());
        assertTrue(err.toString().contains(expected), err.toString());
        assertTrue(err.toString().contains("Usage:"));
        assertFalse(Files.exists(dir.resolve("x")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"rq1-collect", "rq2", "rq3 --benchmark b"})
    void aPasswordComesOnlyFromTheEnvironment(String command) {
        assertEquals(2, run(command + " --statements DIR/sql --database d --user u --out DIR/x", null));
        assertTrue(err.toString().contains("QUERYDOCTOR_PASSWORD"));
    }

    /** Otherwise a wrong folder looks like a successful run, and replaces the results of a good one. */
    @ParameterizedTest
    @ValueSource(strings = {"empty", "missing"})
    void aFolderWithoutStatementsIsAProblem(String folder) throws IOException {
        Path results = Files.writeString(dir.resolve("results.csv"), "good results");
        assertEquals(1, run("rq1-collect --statements DIR/" + folder + " --database d --user u --out DIR/results.csv", "x"));
        assertTrue(err.toString().contains("no statement files"), err.toString());
        assertEquals("good results", Files.readString(results));
    }

    @Test
    void aDatabaseThatCannotBeReachedIsReportedForEachStatement() throws IOException {
        String connection = " --statements DIR/sql --database d --user u --host 127.0.0.1 --port 1 --out DIR/";
        assertEquals(1, run("rq1-collect" + connection + "f.csv", "hidden-password"));
        // The rule that needs no database still counts.
        assertEquals(List.of("statement,mode,status,rules", "S1,ESTIMATED,PARTIAL,NotEqualCondition", "S1,MEASURED,NO_PLAN,"),
                Files.readAllLines(dir.resolve("f.csv")));
        assertEquals(1, run("rq2" + connection + "rq2", "hidden-password"));
        assertTrue(out.toString().contains("skipped S1"), out.toString());
        assertEquals(1, run("rq3 --benchmark b --runs 1" + connection + "rq3", "hidden-password"));
        assertTrue(out.toString().contains("problem S1"), out.toString());
        assertFalse((out.toString() + err).contains("hidden-password"));
    }

    // ---- Files ----

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "'' | not a findings file",
            "a,b | not a findings file",
            "statement,mode,status,rules;S1,ESTIMATED,COMPLETED | line 2",
            "statement,mode,status,rules;S1,ESTIMATED,COMPLETED,;S2,GUESSED,COMPLETED, | line 3"})
    void aDamagedFindingsFileIsNamed(String content, String expected) throws IOException {
        Files.writeString(dir.resolve("f.csv"), content.replace(';', '\n'));
        Files.writeString(dir.resolve("labels.csv"), "id," + String.join(",", Labels.RULES.keySet()) + "\nS1,0,0,0,0,0,0,0,0\n");
        assertEquals(1, run("rq1-score --findings DIR/f.csv --labels DIR/labels.csv --out DIR/x", null));
        assertTrue(err.toString().contains("f.csv") && err.toString().contains(expected), err.toString());
    }

    @Test
    void aMissingFileIsNamedWithTheProblem() {
        assertEquals(1, run("rq1-score --findings DIR/none.csv --labels DIR/none.csv --out DIR/x", null));
        assertTrue(err.toString().contains("none.csv") && err.toString().contains("does not exist"), err.toString());
    }
}
