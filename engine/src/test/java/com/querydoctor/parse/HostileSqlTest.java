package com.querydoctor.parse;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.candidate.BeamSearchGenerator;
import com.querydoctor.candidate.CandidatePruner;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.query.ColumnRef;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.query.TableRef;
import com.querydoctor.model.query.TextRange;
import com.querydoctor.model.schema.ColumnMetadata;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.model.schema.TableMetadata;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Thousands of damaged statements. Each one is accepted or refused with a reason; nothing else may
 * happen. The seed is fixed, so a failure comes back on every run.
 */
class HostileSqlTest {

    private static final int STATEMENTS = 6_000;
    /** Far above the usual few milliseconds, so that a slow computer does not fail the test. */
    private static final long SLOW_NANOS = 5_000_000_000L;

    private static final List<String> PIECES = List.of("'", "\"", "$$", "$tag$", "(", ")", ";", ",", ".", "*", "=",
            "<>", "::int", "$1", "$0", "$99999", "?", ":x", "--", "/*", "*/", "\\", "E'\\'", "U&'", "[", "]", "@",
            "\u0000", "\uD800", "\u00A0", "\u202E", "é", "😀", "NULL", "OR 1=1", "NOT", "AND", "IN (1)", "LIKE",
            "SELECT", "FROM", "WHERE", "ORDER BY", "LIMIT", "LIMIT -1", "UNION", "JOIN", "ON", "AS", "DESC",
            "NULLS FIRST", "DATE '2026-13-99'", "1e999", "999999999999999999999", "CAST(", "CASE WHEN", "\n", "\t");

    private static List<String> statements() throws IOException {
        List<String> all = new ArrayList<>();
        try (Stream<Path> files = Files.list(Path.of("../eval/statements"))) {
            for (Path file : files.sorted().toList()) {
                all.add(Files.readString(file));
            }
        }
        assertTrue(all.size() >= 40, "the evaluation statements are missing");
        return all;
    }

    private static String damaged(List<String> all, Random random) {
        StringBuilder sql = new StringBuilder(all.get(random.nextInt(all.size())));
        for (int change = random.nextInt(4); change >= 0; change--) {
            int at = random.nextInt(sql.length() + 1);
            int end = Math.min(sql.length(), at + random.nextInt(12));
            switch (random.nextInt(6)) {
                case 0 -> sql.delete(at, end);
                case 1 -> sql.setLength(at);
                case 2 -> sql.insert(at, sql.substring(at, end));
                case 3 -> {
                    String other = all.get(random.nextInt(all.size()));
                    sql.replace(at, sql.length(), other.substring(random.nextInt(other.length())));
                }
                default -> sql.insert(at, ' ' + PIECES.get(random.nextInt(PIECES.size())) + ' ');
            }
        }
        return sql.toString();
    }

    @Test
    void aDamagedStatementIsAcceptedOrRefusedWithAReason() throws Exception {
        List<String> all = statements();
        Random random = new Random(20261222);
        int accepted = 0;
        for (int i = 0; i < STATEMENTS; i++) {
            String sql = damaged(all, random);
            long start = System.nanoTime();
            try {
                CheckedStatement checked = new SqlFeatureExtractor().extract(sql, List.of());
                accepted++;
                check(sql, checked);
            } catch (UnsupportedSqlException e) {
                assertFalse(e.getMessage().isBlank(), sql);
                e.source().ifPresent(range -> assertInside(sql, range));
            } catch (RuntimeException | Error e) {
                throw new AssertionError("statement " + i + ": " + sql, e);
            }
            assertTrue(System.nanoTime() - start < SLOW_NANOS, "too slow: " + sql);
        }
        // Otherwise the test would only look at refusals, or hardly damage anything.
        assertTrue(accepted > STATEMENTS / 20 && accepted < STATEMENTS * 3 / 4, "accepted: " + accepted);
    }

    /** What an accepted statement gives must be usable by every later step. */
    private static void check(String sql, CheckedStatement checked) throws UnsupportedSqlException {
        QueryFeatures features = checked.features();
        assertFalse(features.tables().isEmpty());
        features.predicates().forEach(p -> assertInside(sql, p.source()));
        features.sortKeys().forEach(key -> assertInside(sql, key.source()));
        assertDoesNotThrow(() -> new StaticAnalyzer().check(features));

        // Checking the checked text again must change nothing, or something slipped through.
        CheckedStatement again = new SqlFeatureExtractor().extract(checked.plannableSql(), List.of());
        assertEquals(checked.plannableSql(), again.plannableSql());
        assertEquals(features.predicates().size(), again.features().predicates().size());

        SchemaMetadata metadata = metadata(features);
        AnalysisOptions options = AnalysisOptions.DEFAULTS;
        List<IndexCandidate> kept = new CandidatePruner(options).shortlist(
                new BeamSearchGenerator(options).generate(features, List.of(), metadata), features, metadata).kept();
        kept.forEach(candidate -> assertTrue(candidate.toDdl().startsWith("CREATE INDEX ON "), candidate.toDdl()));
    }

    private static void assertInside(String sql, TextRange range) {
        assertTrue(range.start() < range.end() && range.end() <= sql.length(), range + " in " + sql);
    }

    /** A catalog in which every table and column of the statement exists. */
    private static SchemaMetadata metadata(QueryFeatures features) {
        List<TableMetadata> tables = new ArrayList<>();
        for (TableRef table : features.tables()) {
            Stream<ColumnRef> used = Stream.of(
                    features.predicates().stream().map(p -> p.column()),
                    features.predicates().stream().flatMap(p -> p.joinColumn().stream()),
                    features.sortKeys().stream().map(key -> key.column()),
                    features.projections().stream()).flatMap(refs -> refs);
            tables.add(new TableMetadata(tables.size() + 1, table.schema().orElse("public"), table.name(),
                    Optional.of(100_000L), false,
                    used.filter(ref -> ref.tableAlias().equals(table.alias())).map(ColumnRef::column).distinct()
                            .map(name -> new ColumnMetadata(name, "integer", true)).toList()));
        }
        return new SchemaMetadata(tables, List.of());
    }

    /** Input made to exhaust a parser: deep nesting of everything that can be nested. */
    @Test
    void deepNestingIsRefusedInTime() {
        for (int depth : new int[] {20, 200, 2_000}) {
            for (String sql : List.of(
                    "SELECT a FROM t WHERE " + "(".repeat(depth) + "a = 1" + ")".repeat(depth),
                    "SELECT a FROM t WHERE " + "NOT ".repeat(depth) + "a = 1",
                    "SELECT a FROM t WHERE a = " + "- ".repeat(depth) + "1",
                    "SELECT a FROM t WHERE a = 1" + "::int".repeat(Math.min(depth, 1_900)),
                    "SELECT a FROM t WHERE a = " + "CAST(".repeat(Math.min(depth, 700)) + "1"
                            + " AS int)".repeat(Math.min(depth, 700)),
                    "SELECT a FROM t WHERE a = " + "f(".repeat(depth) + "1" + ")".repeat(depth),
                    "SELECT a FROM " + "(SELECT a FROM ".repeat(Math.min(depth, 500)) + "t"
                            + ") s".repeat(Math.min(depth, 500)),
                    "SELECT a FROM t WHERE a = " + "CASE WHEN a = ".repeat(Math.min(depth, 500)) + "1",
                    "(".repeat(depth))) {
                long start = System.nanoTime();
                try {
                    new SqlFeatureExtractor().extract(sql, List.of());
                } catch (UnsupportedSqlException e) {
                    assertFalse(e.getMessage().isBlank());
                } catch (RuntimeException | Error e) {
                    throw new AssertionError(depth + ": " + sql.substring(0, 40), e);
                }
                long millis = (System.nanoTime() - start) / 1_000_000;
                assertTrue(millis < 15_000, millis + " ms at depth " + depth + ": "
                        + sql.substring(0, Math.min(60, sql.length())));
            }
        }
    }
}
