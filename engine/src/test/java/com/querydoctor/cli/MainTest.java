package com.querydoctor.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.model.analysis.AnalysisStatus;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Without a database: port 1 refuses every connection. */
class MainTest {

    @TempDir
    private Path folder;
    private Path file;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @BeforeEach
    void writeQuery() throws IOException {
        file = folder.resolve("query.sql");
        Files.writeString(file, "﻿SELECT id\nFROM orders\nWHERE status <> 'hidden-value'\nLIMIT 5;\n");
    }

    private int run(String arguments) {
        return Main.run(arguments.replace("FILE", file.toString()).split(" "), "hidden-password",
                new PrintStream(out), new PrintStream(err));
    }

    @Test
    void withoutAConnectionTheStaticFindingsRemain() {
        assertEquals(0, run("--file FILE --database d --user u --port 1"));
        String text = out.toString();
        assertTrue(text.startsWith("QueryDoctor report: PARTIAL"), text);
        assertTrue(text.contains("The database cannot be reached"), text);
        assertTrue(text.contains("[WARNING] LimitWithoutOrder"), text);
        assertTrue(text.contains("[INFO] NotEqualCondition"), text);
        assertTrue(text.contains("line 3: status <> 'hidden-value'"), text);
        assertFalse(text.contains("Suggested indexes"), text);
        assertFalse((text + err).contains("hidden-password"));
    }

    @Test
    void aFileFromWindowsPowerShellIsRead() throws IOException {
        Files.writeString(file, "\uFEFFDELETE FROM orders", StandardCharsets.UTF_16LE);
        assertEquals(1, run("--file FILE --database d --user u"));
        assertTrue(out.toString().contains("Only SELECT statements"), out.toString());
    }

    @Test
    void anUnsupportedStatementNamesTheReason() throws IOException {
        Files.writeString(file, "DELETE FROM orders");
        assertEquals(1, run("--file FILE --database d --user u"));
        assertTrue(out.toString().startsWith("QueryDoctor report: UNSUPPORTED"), out.toString());
        assertTrue(out.toString().contains("Only SELECT statements"), out.toString());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "--database d --user u                             | --file is required",
            "--file FILE --user u                              | --database is required",
            "--file FILE --database d --user u --password x    | Unknown option: --password",
            "--file FILE --database d --user                   | missing after --user",
            "--file FILE --file FILE --database d --user u     | only once",
            "--file nothing.sql --database d --user u          | Cannot read the file nothing.sql",
            "--file FILE --database d --user u --port 70000    | from 1 to 65535",
            "--file FILE --database d --user u --budget many   | --budget needs a number",
            "--file FILE --database d --user u --param 128     | TYPE=VALUE",
            "--file FILE --database d --user u --param =128    | TYPE=VALUE",
            "--file FILE --database d --user u --port 0        | from 1 to 65535",
            "--file FILE --database d --user u --budget 101    | from 1 to 100",
            "--file FILE --database d --user u --timeout 0     | from 1 to 3600",
            "--file FILE --database d --user u --timeout 3601  | from 1 to 3600",
            "--file FILE --database d --user u --plan no.json  | Cannot read the file no.json",
            "--file FILE --database d --user u --host a/b      | host",
            "--file FILE --database d --user u --benchmark x --runs 201 | from 1 to 200",
            "--file FILE --database d --user u --stdio         | Unknown option: --stdio",
            "FILE                                              | Unknown option"})
    void wrongUsageIsExplained(String arguments, String reason) {
        assertEquals(2, run(arguments));
        assertTrue(err.toString().contains(reason), err.toString());
        assertTrue(err.toString().contains("Usage:"));
        assertEquals("", out.toString());
    }

    @Test
    void noArgumentsAtAllShowTheUsage() {
        assertEquals(2, Main.run(new String[0], "", new PrintStream(out), new PrintStream(err)));
        assertTrue(err.toString().contains("--file is required") && err.toString().contains("Usage:"), err.toString());
    }

    @Test
    void everyOptionIsAccepted() throws IOException {
        Path plan = Files.writeString(folder.resolve("plan.json"), "[]");
        assertEquals(0, run("--file FILE --database d --user u --host localhost --port 1 --schema s --budget 100"
                + " --timeout 3600 --root-cert none.crt --plan " + plan), err.toString());
        assertEquals("", err.toString());
    }

    @Test
    void sampleValuesBelongToThePlaceholdersInOrder() throws IOException {
        Files.writeString(file, "SELECT id FROM orders WHERE id = $1 AND note = $2");
        assertEquals(1, run("--file FILE --database d --user u --port 1 --param bigint=1"));
        assertTrue(out.toString().startsWith("QueryDoctor report: UNSUPPORTED"), out.toString());
        out.reset();
        // Only the first = ends the type.
        assertEquals(0, run("--file FILE --database d --user u --port 1 --param bigint=1 --param text=a=b"),
                out.toString());
    }

    @Test
    void aFileThatIsNoTextIsRefused() throws IOException {
        Files.write(file, new byte[] {'S', (byte) 0xE9, 'L'}); // Windows-1252, not UTF-8.
        assertEquals(2, run("--file FILE --database d --user u"));
        assertTrue(err.toString().contains("as UTF-8 text"), err.toString());
        err.reset();
        assertEquals(2, run("--file " + folder + " --database d --user u"));
        assertTrue(err.toString().contains("Cannot read the file"), err.toString());
    }

    @Test
    void bothByteOrdersOfUtf16AreRead() throws IOException {
        Files.writeString(file, "\uFEFFDELETE FROM orders", StandardCharsets.UTF_16BE);
        assertEquals(1, run("--file FILE --database d --user u"));
        assertTrue(out.toString().contains("Only SELECT statements"), out.toString());
    }

    @Test
    void aBenchmarkWithoutAConnectionFails() {
        assertEquals(1, run("--file FILE --database d --user u --port 1 --benchmark id --runs 200"));
        assertTrue(out.toString().startsWith("QueryDoctor benchmark: FAILED"), out.toString());
        assertTrue(out.toString().contains("The database cannot be reached"), out.toString());
        assertFalse((out.toString() + err).contains("hidden-password"));
    }

    @Test
    void theExitCodeIsTheSameForBothCommands() {
        assertEquals(List.of(0, 0, 1, 1, 1), Stream.of(AnalysisStatus.COMPLETED, AnalysisStatus.PARTIAL,
                AnalysisStatus.UNSUPPORTED, AnalysisStatus.FAILED, AnalysisStatus.CANCELLED).map(Main::exitCode).toList());
    }

    @Test
    void percentagesAreNeverRoundedToAllOrNothing() {
        assertEquals(List.of("100.0%", "over 99.9%", "50.0%", "under 0.1%", "0.0%"),
                Stream.of(1.0, 0.9996, 0.5, 0.0004, 0.0).map(ReportFormatter::percent).toList());
    }

    /** Without a terminal, for example in a script, nobody can answer a question. */
    @Test
    void aMissingPasswordIsExplainedAndNotWaitedFor() throws Exception {
        Path input = Files.createFile(folder.resolve("empty"));
        ProcessBuilder builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", "target/classes", "com.querydoctor.cli.Main",
                "--file", file.toString(), "--database", "d", "--user", "u")
                .redirectInput(input.toFile()).redirectErrorStream(true)
                .redirectOutput(folder.resolve("output").toFile());
        builder.environment().remove(Main.PASSWORD_VARIABLE);
        Process process = builder.start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "still waiting");
            String text = Files.readString(folder.resolve("output"));
            assertEquals(2, process.exitValue(), text);
            assertTrue(text.contains("Set the environment variable QUERYDOCTOR_PASSWORD"), text);
        } finally {
            process.destroyForcibly().waitFor();
        }
    }
}
