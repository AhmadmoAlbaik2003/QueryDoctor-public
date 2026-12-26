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
import com.querydoctor.parse.CheckedStatement;
import com.querydoctor.parse.SqlFeatureExtractor;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * What must hold for every supported query, checked on 100 random ones. The seed is fixed, so that every
 * run checks the same queries.
 */
class GeneratedQueriesIT {

    private static final int QUERIES = 100;
    private static final String INDEXES = "SELECT replace(indexdef, indexname, '#') FROM pg_indexes ORDER BY 1";
    private static final List<String> ORDERS = List.of("id", "customer_id", "region", "status", "total_amount",
            "created_at");
    private static final List<String> CUSTOMERS = List.of("id", "full_name", "email", "created_at");
    private static final List<String> SPACES = List.of(" ", " ", " ", "\n", "\t", "\r\n  ", " /* \u00e9\uD83D\uDE00 */ ",
            " -- it's a comment\n");

    private final Random random = new Random(20261226);

    /** @param conditions the text of each condition as it stands in the statement */
    private record Query(String sql, List<String> conditions) {
    }

    private <T> T any(List<T> list) {
        return list.get(random.nextInt(list.size()));
    }

    private String spelled(String column) {
        return any(List.of(column, column, column.toUpperCase(Locale.ROOT), '"' + column + '"'));
    }

    private Query query(Statement database) throws SQLException {
        boolean join = random.nextBoolean();
        List<String> conditions = new ArrayList<>();
        String from = "orders o";
        if (join) {
            conditions.add("o.customer_id = c.id");
            from += any(SPACES) + "JOIN customers c ON o.customer_id = c.id";
        }
        List<String> where = new ArrayList<>();
        for (int i = random.nextInt(4); i > 0; i--) {
            boolean onOrders = !join || random.nextInt(3) > 0;
            String table = onOrders ? "orders" : "customers";
            String name = any(onOrders ? ORDERS : CUSTOMERS);
            String column = (onOrders ? "o." : "c.") + spelled(name);
            String value = "'" + column(database, "SELECT " + name + "::text FROM " + table + " OFFSET "
                    + random.nextInt(1000) + " LIMIT 1").get(0).replace("'", "''") + "'";
            where.add(any(List.of(column + any(SPACES) + "=" + any(SPACES) + value, column + " = " + value,
                    column + ">=" + value, value + " > " + column, column + " <> " + value)));
        }
        conditions.addAll(where);
        String sql = "SELECT o." + spelled(any(ORDERS)) + "," + any(SPACES) + "o.id" + any(SPACES) + "FROM " + from
                + (where.isEmpty() ? "" : any(SPACES) + "WHERE " + String.join(any(SPACES) + "AND ", where))
                + any(List.of("", " ORDER BY o." + any(ORDERS), " ORDER BY o." + spelled(any(ORDERS)) + " DESC, o.id"))
                + any(List.of("", " LIMIT 1", any(SPACES) + "LIMIT 20"));
        return new Query(sql, conditions);
    }

    @Test
    void everyReportFitsItsQueryAndTheDatabase() throws Exception {
        int suggested = 0;
        try (Connection connection = TestDatabase.adminConnection("qd_small");
                Statement database = connection.createStatement()) {
            connection.setAutoCommit(false); // Every index built here is rolled back.
            List<String> before = column(database, INDEXES);
            for (int i = 0; i < QUERIES; i++) {
                Query query = query(database);
                String sql = query.sql();
                CheckedStatement checked = new SqlFeatureExtractor().extract(sql, List.of());
                assertEquals(query.conditions().stream().sorted().toList(), checked.features().predicates().stream()
                        .map(p -> sql.substring(p.source().start(), p.source().end())).sorted().toList(), sql);
                assertEquals(column(database, "EXPLAIN " + sql), column(database, "EXPLAIN " + checked.plannableSql()),
                        "PostgreSQL must plan the same query: " + sql);

                AnalysisReport report = new AnalysisCoordinator().analyze(new AnalysisRequest("g", sql, List.of(), "p", 0,
                        Optional.empty(), AnalysisOptions.DEFAULTS), TestDatabase.reader("qd_small"),
                        new AnalysisControl(stage -> { }));
                assertEquals(AnalysisStatus.COMPLETED, report.status(), sql + report.problem());
                for (Recommendation recommendation : report.recommendations()) {
                    database.execute(recommendation.candidate().toDdl(
                            recommendation.candidate().relationName(), "suggested"));
                    String built = column(database, "SELECT replace(indexdef, indexname, '#') FROM pg_indexes "
                            + "WHERE indexname = 'suggested'").get(0);
                    connection.rollback();
                    assertFalse(before.contains(built), "there is such an index already: " + built);
                    suggested++;
                }
            }
            assertEquals(before, column(database, INDEXES));
        }
        assertTrue(suggested > QUERIES / 2, "only " + suggested + " suggestions");
    }

    private static List<String> column(Statement database, String sql) throws SQLException {
        List<String> values = new ArrayList<>();
        try (ResultSet rows = database.executeQuery(sql)) {
            while (rows.next()) {
                values.add(rows.getString(1));
            }
        }
        return values;
    }
}
