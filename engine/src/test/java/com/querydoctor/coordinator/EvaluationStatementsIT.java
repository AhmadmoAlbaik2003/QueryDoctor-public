package com.querydoctor.coordinator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.TestDatabase;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.index.Recommendation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Every statement of the evaluation, from the text to the advice. */
class EvaluationStatementsIT {

    private static List<Path> files(String folder) throws Exception {
        try (Stream<Path> files = Files.list(Path.of("../eval", folder))) {
            return files.filter(file -> file.toString().endsWith(".sql")).sorted().toList();
        }
    }

    private static AnalysisReport analyze(Path file) throws Exception {
        return new AnalysisCoordinator().analyze(new AnalysisRequest("r", Files.readString(file), List.of(), "bench", 1,
                Optional.empty(), AnalysisOptions.DEFAULTS), TestDatabase.benchOwner(), new AnalysisControl(stage -> { }));
    }

    private static String plan(Statement statement, String sql) throws Exception {
        StringBuilder plan = new StringBuilder();
        try (ResultSet rows = statement.executeQuery("EXPLAIN " + sql)) {
            while (rows.next()) {
                plan.append(rows.getString(1)).append('\n');
            }
        }
        return plan.toString();
    }

    /** The advice must hold for real: each suggested index can be built, and PostgreSQL then uses it. */
    @Test
    void everySuggestedIndexCanBeBuiltAndIsUsed() throws Exception {
        List<Path> files = files("statements");
        assertEquals(44, files.size());
        int suggestions = 0;
        List<String> unused = new ArrayList<>();
        try (Connection connection = TestDatabase.adminConnection("qd_bench");
                Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            for (Path file : files) {
                AnalysisReport report = analyze(file);
                assertEquals(AnalysisStatus.COMPLETED, report.status(), file + ": " + report.problem());
                for (Recommendation recommendation : report.recommendations()) {
                    String ddl = recommendation.candidate().toDdl();
                    statement.execute(ddl.replace("CREATE INDEX ON", "CREATE INDEX suggested ON"));
                    if (!plan(statement, Files.readString(file)).contains("suggested")) {
                        unused.add(file.getFileName() + ": " + ddl);
                    }
                    connection.rollback();
                    suggestions++;
                }
            }
        }
        assertTrue(suggestions > 40, "suggestions: " + suggestions);
        assertEquals(List.of(), unused);
    }

    @Test
    void everyUnsupportedStatementIsRefusedWithAReason() throws Exception {
        List<Path> files = files("unsupported");
        assertEquals(12, files.size());
        for (Path file : files) {
            AnalysisReport report = analyze(file);
            assertEquals(AnalysisStatus.UNSUPPORTED, report.status(), file.toString());
            assertFalse(report.problem().orElseThrow().message().isBlank());
            assertEquals(List.of(), report.recommendations());
        }
    }
}
