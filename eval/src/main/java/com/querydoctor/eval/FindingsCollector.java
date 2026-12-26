package com.querydoctor.eval;

import com.querydoctor.coordinator.AnalysisControl;
import com.querydoctor.coordinator.AnalysisCoordinator;
import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.db.DatabaseException;
import com.querydoctor.db.DatabaseSession;
import com.querydoctor.db.MeasuredPlanReader;
import com.querydoctor.db.SessionManager;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.parse.SqlFeatureExtractor;
import com.querydoctor.parse.UnsupportedSqlException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Runs every rule on every statement of a folder (RQ1), once on the estimated plan as in normal use
 * and once on a measured plan, because two rules need actual row counts.
 */
final class FindingsCollector {

    /** How the plan behind the findings was made. */
    enum Mode { ESTIMATED, MEASURED }

    /** The rules that fired for one statement in one mode. */
    record Row(String statement, Mode mode, String status, TreeSet<String> rules) {
    }

    static final List<String> HEADER = List.of("statement", "mode", "status", "rules");

    private static final Duration TIME = Duration.ofSeconds(120);

    /** Statement files {@code *.sql} of a folder, sorted by name; the name without .sql is the id. */
    static List<Path> statements(Path folder) throws IOException {
        List<Path> statements = List.of();
        if (Files.isDirectory(folder)) {
            try (Stream<Path> files = Files.list(folder)) {
                statements = files.filter(f -> f.getFileName().toString().endsWith(".sql")).sorted().toList();
            }
        }
        if (statements.isEmpty()) {
            throw new IOException("There are no statement files (*.sql) in " + folder + ".");
        }
        return statements;
    }

    static String id(Path file) {
        String name = file.getFileName().toString();
        return name.substring(0, name.length() - ".sql".length());
    }

    List<Row> collect(List<Path> files, ConnectionProfile profile) throws IOException {
        List<Row> rows = new ArrayList<>();
        for (Path file : files) {
            String sql = Files.readString(file);
            rows.add(row(id(file), Mode.ESTIMATED, analyze(sql, Optional.empty(), profile)));
            Optional<String> measured;
            try {
                measured = Optional.of(measuredPlan(sql, profile));
            } catch (UnsupportedSqlException | DatabaseException e) {
                rows.add(new Row(id(file), Mode.MEASURED, "NO_PLAN", new TreeSet<>()));
                continue;
            }
            rows.add(row(id(file), Mode.MEASURED, analyze(sql, measured, profile)));
        }
        return rows;
    }

    private static AnalysisReport analyze(String sql, Optional<String> savedPlan, ConnectionProfile profile) {
        AnalysisOptions d = AnalysisOptions.DEFAULTS;
        AnalysisOptions options = new AnalysisOptions(d.beamWidth(), d.maxKeyColumns(), d.plannerCallBudget(),
                d.noiseThreshold(), d.minRows(), d.sortLimitFactor(), TIME);
        AnalysisRequest request = new AnalysisRequest("rq1", sql, List.of(), profile.id(), 0, savedPlan, options);
        return new AnalysisCoordinator().analyze(request, profile, new AnalysisControl(stage -> { }));
    }

    private static String measuredPlan(String sql, ConnectionProfile profile)
            throws UnsupportedSqlException, DatabaseException {
        String plannable = new SqlFeatureExtractor().extract(sql, List.of()).plannableSql();
        try (DatabaseSession session = new SessionManager().open(profile, TIME)) {
            return new MeasuredPlanReader().json(session, plannable);
        }
    }

    private static Row row(String id, Mode mode, AnalysisReport report) {
        TreeSet<String> rules = new TreeSet<>();
        report.findings().stream().map(PlanFinding::ruleId).forEach(rules::add);
        return new Row(id, mode, report.status().name(), rules);
    }

    static void write(Path file, List<Row> rows) throws IOException {
        List<List<?>> lines = new ArrayList<>();
        rows.forEach(r -> lines.add(List.of(r.statement(), r.mode(), r.status(), String.join(";", r.rules()))));
        Csv.write(file, HEADER, lines);
    }

    static List<Row> read(Path file) throws IOException {
        List<List<String>> lines = Csv.read(file);
        if (lines.isEmpty() || !lines.get(0).equals(HEADER)) {
            throw new IOException(file + " is not a findings file: its header must be " + String.join(",", HEADER));
        }
        List<Row> rows = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            List<String> line = lines.get(i);
            if (line.size() != HEADER.size()
                    || Stream.of(Mode.values()).noneMatch(mode -> mode.name().equals(line.get(1)))) {
                throw new IOException(file + " is damaged in line " + (i + 1) + ".");
            }
            TreeSet<String> rules = new TreeSet<>();
            for (String rule : line.get(3).split(";")) {
                if (!rule.isBlank()) {
                    rules.add(rule.trim());
                }
            }
            rows.add(new Row(line.get(0), Mode.valueOf(line.get(1)), line.get(2), rules));
        }
        return rows;
    }
}
