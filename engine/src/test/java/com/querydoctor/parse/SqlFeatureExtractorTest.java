package com.querydoctor.parse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.query.ColumnRef;
import com.querydoctor.model.query.Predicate;
import com.querydoctor.model.query.Predicate.Kind;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.query.SortKey;
import com.querydoctor.model.query.TableRef;
import com.querydoctor.model.query.TextRange;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SqlFeatureExtractorTest {

    /** Listing 1.1. */
    private static final String RUNNING_QUERY = """
            SELECT id, total_amount, created_at
            FROM orders
            WHERE customer_id = 128
              AND status = 'PAID'
              AND created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'
            ORDER BY created_at DESC
            LIMIT 20;
            """;

    private static QueryFeatures extract(String sql) throws UnsupportedSqlException {
        return extract(sql, 0);
    }

    private static QueryFeatures extract(String sql, int parameters) throws UnsupportedSqlException {
        return new SqlFeatureExtractor().extract(new SqlParserAdapter().parse(sql), parameters);
    }

    private static UnsupportedSqlException rejected(String sql) {
        return assertThrows(UnsupportedSqlException.class, () -> extract(sql), sql);
    }

    private static String text(String sql, TextRange range) {
        return sql.substring(range.start(), range.end());
    }

    private static ColumnRef orders(String column) {
        return new ColumnRef("orders", column);
    }

    @Test
    void runningQueryGivesTheFeaturesOfTable310() throws Exception {
        QueryFeatures features = extract(RUNNING_QUERY);

        assertEquals(List.of(new TableRef(Optional.empty(), "orders", "orders")), features.tables());
        assertEquals(List.of(Kind.EQUALITY, Kind.EQUALITY, Kind.RANGE),
                features.predicates().stream().map(Predicate::kind).toList());
        assertEquals(List.of(orders("customer_id"), orders("status"), orders("created_at")),
                features.predicates().stream().map(Predicate::column).toList());
        assertEquals(1, features.sortKeys().size());
        SortKey sortKey = features.sortKeys().get(0);
        assertEquals(orders("created_at"), sortKey.column());
        assertTrue(sortKey.descending() && sortKey.hasDefaultNullOrder());
        assertEquals(List.of(orders("id"), orders("total_amount"), orders("created_at")), features.projections());
        assertEquals(Optional.of(20L), features.limit());
        assertEquals(List.of(), new StaticAnalyzer().check(features));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n", "\n\t", " -- Größe €😀\n"})
    void everyConditionKeepsItsPositionInTheText(String lineBreak) throws Exception {
        String sql = RUNNING_QUERY.replace("\n", lineBreak);
        QueryFeatures features = extract(sql);

        assertEquals(List.of("customer_id = 128", "status = 'PAID'",
                        "created_at >= TIMESTAMPTZ '2026-01-01 00:00:00+00'"),
                features.predicates().stream().map(p -> text(sql, p.source())).toList());
        assertEquals("created_at", text(sql, features.sortKeys().get(0).source()));
        assertTrue(features.sortKeys().get(0).source().start() > sql.indexOf("ORDER BY"));
    }

    @Test
    void joinsAndAliasesAreResolved() throws Exception {
        String sql = "SELECT o.id, c.* FROM public.orders o JOIN customers AS c ON o.customer_id = c.id AND c.id > 5 "
                + "INNER JOIN \"Items\" i ON (i.order_id = o.id) WHERE O.Status = 'PAID' ORDER BY c.full_name";
        QueryFeatures features = extract(sql);

        assertEquals(List.of(new TableRef(Optional.of("public"), "orders", "o"),
                new TableRef(Optional.empty(), "customers", "c"),
                new TableRef(Optional.empty(), "Items", "i")), features.tables());
        assertEquals(List.of(Kind.JOIN, Kind.RANGE, Kind.JOIN, Kind.EQUALITY),
                features.predicates().stream().map(Predicate::kind).toList());
        assertEquals(Optional.of(new ColumnRef("c", "id")), features.predicates().get(0).joinColumn());
        assertEquals(new ColumnRef("o", "status"), features.predicates().get(3).column());
        assertEquals(List.of(new ColumnRef("o", "id"), new ColumnRef("c", ColumnRef.ALL)), features.projections());
        assertEquals(List.of(), new StaticAnalyzer().check(features));
    }

    @Test
    void aCommaJoinIsAJoinToo() throws Exception {
        assertEquals(Kind.JOIN,
                extract("SELECT a.x FROM a, b WHERE a.x = b.y").predicates().get(0).kind());
    }

    @ParameterizedTest
    @CsvSource({"5 < a, >", "5 <= a, >=", "5 > a, <", "5 >= a, <=", "5 = a, ="})
    void aConstantOnTheLeftTurnsTheOperatorAround(String condition, String operator) throws Exception {
        assertEquals(operator, extract("SELECT a FROM t WHERE " + condition).predicates().get(0).operator());
    }

    @ParameterizedTest
    @ValueSource(strings = {"a = -3", "a = 1.5", "a = '5'::int", "a = CAST('x' AS varchar(10))", "a = 1::numeric(10,2)",
            "a = CAST('x' AS timestamp(3) with time zone)", "a = true",
            "a = DATE '2026-01-01'", "a = 'it''s'", "a = '2026-01-01'::timestamp with time zone",
            "(a = 1)", "((a = 1) AND (b = 2))", "a = $1"})
    void supportedConstants(String condition) throws Exception {
        assertEquals(Kind.EQUALITY, extract("SELECT a FROM t WHERE " + condition, 1).predicates().get(0).kind());
    }

    @Test
    void betweenIsARange() throws Exception {
        String sql = "SELECT a FROM t WHERE b = 1 AND a BETWEEN 1 AND 20 AND c = 2";
        Predicate between = extract(sql).predicates().get(1);

        assertEquals(Kind.RANGE, between.kind());
        assertEquals("a BETWEEN 1 AND 20", text(sql, between.source()));
    }

    @Test
    void orderByLooksAtTheSelectListFirst() throws Exception {
        assertEquals(new ColumnRef("t", "b"),
                extract("SELECT b AS a FROM t ORDER BY a").sortKeys().get(0).column());
        assertEquals(new ColumnRef("t", "a"),
                extract("SELECT b AS a FROM t ORDER BY t.a").sortKeys().get(0).column());
        rejected("SELECT a, b AS a FROM t ORDER BY a");
    }

    /** The rejection set for FR-03 and Table 3.12. */
    @ParameterizedTest
    @ValueSource(strings = {
            "", "   ", ";", "-- nothing",
            "SELECT a FROM t; DROP TABLE t", "SELECT a FROM t; SELECT a FROM t", "SELECT a FROM t garbage here",
            "INSERT INTO t VALUES (1)", "UPDATE t SET a = 1", "DELETE FROM t", "DROP TABLE t", "TRUNCATE t",
            "CREATE INDEX ON t (a)", "EXPLAIN ANALYZE DELETE FROM t", "EXPLAIN SELECT a FROM t",
            "TABLE t", "VALUES (1)", "(SELECT a FROM t)", "SELECT 1",
            "WITH x AS (DELETE FROM t RETURNING *) SELECT * FROM x", "WITH x AS (SELECT a FROM t) SELECT a FROM x",
            "SELECT a FROM t UNION SELECT a FROM u", "SELECT a INTO b FROM t",
            "SELECT a FROM t FOR UPDATE", "SELECT a FROM t FOR SHARE", "SELECT a FROM t FOR NO KEY UPDATE",
            "SELECT DISTINCT a FROM t", "SELECT a FROM t GROUP BY a", "SELECT count(*) FROM t",
            "SELECT a FROM t GROUP BY a HAVING a > 1", "SELECT sum(a) OVER (PARTITION BY b) FROM t",
            "SELECT a FROM (SELECT a FROM t) s", "SELECT a FROM generate_series(1, 5) a",
            "SELECT a FROM t WHERE a = (SELECT 1)", "SELECT a FROM t WHERE a IN (SELECT a FROM u)",
            "SELECT a FROM t WHERE EXISTS (SELECT 1 FROM u)", "SELECT (SELECT a FROM u) FROM t",
            "SELECT pg_sleep(10) FROM t", "SELECT a FROM t WHERE a = pg_sleep(10)",
            "SELECT a FROM t ORDER BY pg_sleep(10)", "SELECT a FROM t WHERE lower(a) = 'x'",
            "SELECT a FROM t WHERE a = 1 OR b = 2", "SELECT a FROM t WHERE (a = 1 OR b = 2) AND c = 3",
            "SELECT a FROM t WHERE NOT a = 1", "SELECT a FROM t WHERE a IN (1, 2)", "SELECT a FROM t WHERE a LIKE 'x%'",
            "SELECT a FROM t WHERE a IS NULL", "SELECT a FROM t WHERE a = NULL", "SELECT a FROM t WHERE b",
            "SELECT a FROM t WHERE a BETWEEN 1 AND pg_sleep(10)", "SELECT a FROM t WHERE a BETWEEN pg_sleep(10) AND 1",
            "SELECT a[1] FROM t", "SELECT a FROM t WHERE a[1] = 1", "SELECT a FROM t WHERE a = 1 (+)",
            "SELECT a FROM t WHERE a NOT BETWEEN 1 AND 2", "SELECT a FROM t WHERE a BETWEEN SYMMETRIC 2 AND 1",
            "SELECT a FROM t WHERE a + 1 = 2", "SELECT a FROM t WHERE a = b", "SELECT a FROM t WHERE 1 = 1",
            "SELECT a FROM t WHERE a = '1'::evil", "SELECT a FROM t WHERE a = b::int",
            "SELECT a FROM t WHERE a = ?", "SELECT a FROM t WHERE a = :name", "SELECT a FROM t WHERE a = $1",
            "SELECT a FROM t WHERE a = current_user", "SELECT current_user FROM t",
            "SELECT a.x FROM a LEFT JOIN b ON a.x = b.x", "SELECT a.x FROM a JOIN b USING (x)",
            "SELECT a.x FROM a NATURAL JOIN b", "SELECT a.x FROM a CROSS JOIN b",
            "SELECT a.x FROM a JOIN b ON a.x > b.x", "SELECT x FROM a JOIN b ON a.x = b.x",
            "SELECT z.x FROM a", "SELECT orders.id FROM orders o", "SELECT a.x FROM a JOIN a ON a.x = a.y",
            "SELECT a FROM t LIMIT 5 OFFSET 3", "SELECT a FROM t LIMIT ALL", "SELECT a FROM t LIMIT $1",
            "SELECT a FROM t LIMIT 3, 5", "SELECT a FROM t FETCH FIRST 5 ROWS ONLY", "SELECT TOP 5 a FROM t",
            "SELECT a FROM t LIMIT 99999999999999999999",
            "SELECT a FROM ONLY t", "SELECT a FROM t TABLESAMPLE SYSTEM (10)", "SELECT a FROM t@remote",
            "SELECT a FROM t ORDER BY 1", "SELECT a FROM t ORDER BY a + 1",
            "SELECT a FROM t WHERE a = 1 WINDOW w AS (ORDER BY a)"})
    void unsupportedStatementsAreRejectedWithAReason(String sql) {
        assertFalse(rejected(sql).getMessage().isBlank());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "SELECT a FROM t WHERE a = 1 OR b = 2 | OR",
            "SELECT a FROM t FOR UPDATE | FOR UPDATE",
            "'  ' | no SQL statement",
            "SELECT a FROM t UNION SELECT a FROM u | UNION",
            "SELECT a INTO b FROM t | SELECT INTO",
            "SELECT DISTINCT a FROM t | DISTINCT",
            "SELECT a FROM t GROUP BY a | GROUP BY",
            "SELECT a FROM t LIMIT 5 OFFSET 3 | OFFSET",
            "SELECT a FROM t FETCH FIRST 5 ROWS ONLY | Write LIMIT",
            "SELECT 1 | reads no table",
            "SELECT a.x FROM a LEFT JOIN b ON a.x = b.x | Outer joins",
            "SELECT a.x FROM a JOIN b USING (x) | USING",
            "WITH x AS (SELECT a FROM t) SELECT a FROM x | CTE",
            "SELECT a FROM t; DROP TABLE t | one statement",
            "SELECT a FROM (SELECT a FROM t) s | Subqueries",
            "SELECT x FROM a JOIN b ON a.x = b.x | column x needs"})
    void theReasonNamesTheConstruct(String sql, String expected) {
        String message = rejected(sql).getMessage();
        assertTrue(message.contains(expected), message);
    }

    @Test
    void aReasonPointsAtTheTextAndNeverRepeatsAValue() {
        String sql = "SELECT a FROM t WHERE b = 1 AND a = my_function('secret')";
        UnsupportedSqlException e = rejected(sql);

        assertEquals("my_function('secret')", text(sql, e.source().orElseThrow()));
        assertFalse(e.getMessage().contains("secret"));
        UnsupportedSqlException syntax = rejected("SELECT FROM WHERE 'secret' ==");
        assertFalse(syntax.getMessage().contains("secret"));
        assertEquals(null, syntax.getCause());
    }

    @Test
    void theCheckedTextIsWhatGetsPlanned() throws Exception {
        // PostgreSQL nests comments and JSqlParser may not, so the original text is never sent.
        String checked = new SqlParserAdapter().parse("SELECT a /* x */ FROM t -- y\n WHERE a = 'It''s'").toString();

        assertEquals("SELECT a FROM t WHERE a = 'It''s'", checked);
        assertFalse(new SqlParserAdapter().parse(RUNNING_QUERY).toString().contains(";"));
    }

    @Test
    void veryLongInputIsHandled() throws Exception {
        String chain = "SELECT a FROM t WHERE a = 1" + " AND a = 1".repeat(990);
        assertEquals(991, extract(chain).predicates().size());

        rejected("SELECT a FROM t WHERE a = 1" + " AND a = 1".repeat(1_000));
        rejected("SELECT a FROM t WHERE " + "(".repeat(4_900) + "a = 1 OR b = 2" + ")".repeat(4_900));
    }

    /** Rare syntax that the parser knows, in places where only plain forms are supported. */
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * EXCEPT (a) FROM t", "SELECT t.* EXCEPT (a) FROM t", "SELECT a.b.c FROM b",
            "SELECT a FROM t WHERE a = 1 && b = 2", "SELECT a FROM t WHERE (a, b) = (1, 2)",
            "SELECT a FROM t WHERE a ~ 'x'", "SELECT a FROM t WHERE a <=> 1", "SELECT a FROM t WHERE a IS DISTINCT FROM 1",
            "SELECT a FROM t WHERE 1 BETWEEN a AND 2", "SELECT a FROM t WHERE a BETWEEN b AND 2",
            "SELECT a FROM t WHERE a = 1 BETWEEN 1 AND 2", "SELECT a FROM t WHERE a = E'x'", "SELECT a FROM t WHERE a = -b",
            "SELECT a FROM t WHERE a = $0", "SELECT a FROM t WHERE a = ?1", "SELECT a FROM t WHERE a = B'1'",
            "SELECT a FROM t ORDER BY a USING <", "SELECT a FROM t ORDER BY true", "SELECT a FROM t WHERE true",
            "SELECT s.t.a FROM t", "SELECT a FROM t LIMIT 1 BY a", "SELECT a FROM t LIMIT 1 + 1", "SELECT a FROM t LIMIT -1",
            "SELECT a FROM t LIMIT NULL", "SELECT a FROM user", "SELECT order FROM t", "SELECT a AS \"\" FROM t",
            "SELECT a FROM t WHERE a = INTERVAL '1 day'", "SELECT a FROM t WHERE a = ARRAY[1]",
            "SELECT a.x FROM a FULL JOIN b ON a.x = b.x", "SELECT a.x FROM a RIGHT JOIN b ON a.x = b.x",
            "SELECT a.x FROM a JOIN (SELECT 1) b ON a.x = b.x", "SELECT a.x FROM a, LATERAL f(a.x) b",
            "SELECT a.x FROM a JOIN b ON a.x = b.x ON a.y = b.y", "SELECT a FROM t HAVING a > 1"})
    void rareFormsAreRejectedToo(String sql) {
        assertFalse(rejected(sql).getMessage().isBlank());
    }

    @Test
    void theSameNameTwiceForOneColumnIsNotAmbiguous() throws Exception {
        assertEquals(new ColumnRef("t", "a"),
                extract("SELECT a, t.a FROM t ORDER BY a").sortKeys().get(0).column());
    }

    @ParameterizedTest
    @CsvSource({"a, false, false", "a DESC, true, true", "a NULLS FIRST, false, true", "a DESC NULLS LAST, true, false",
        "a ASC NULLS LAST, false, false"})
    void theOrderOfNullsFollowsTheDirectionUnlessItIsWritten(String key, boolean descending, boolean nullsFirst)
            throws Exception {
        SortKey sortKey = extract("SELECT a FROM t ORDER BY " + key).sortKeys().get(0);
        assertEquals(descending, sortKey.descending());
        assertEquals(nullsFirst, sortKey.nullsFirst());
    }

    @Test
    void namesFollowTheRulesOfPostgreSql() throws Exception {
        QueryFeatures features = extract("SELECT \"Id\", ÜBER FROM \"My \"\"Table\" WHERE FALSE = a AND b = -1.5");
        assertEquals("My \"Table", features.tables().get(0).name());
        assertEquals(List.of("Id", "über"), features.projections().stream().map(ColumnRef::column).toList());
        assertEquals("a", features.predicates().get(0).column().column());
    }

    @Test
    void staticRulesFireAndStaySilent() throws Exception {
        assertEquals(List.of("LimitWithoutOrder"), rules("SELECT a FROM t LIMIT 5"));
        assertEquals(List.of(), rules("SELECT a FROM t"));
        assertEquals(List.of("NotEqualCondition"), rules("SELECT a FROM t WHERE a <> 1"));
        assertEquals(List.of("NotEqualCondition"), rules("SELECT a FROM t WHERE a != 1"));
        assertEquals(List.of("UnjoinedTable"), rules("SELECT a.x FROM a, b WHERE a.x = 1"));
        // c is reached only through b, and the conditions come in the unhelpful order.
        assertEquals(List.of(), rules("SELECT a.x FROM a, b, c WHERE c.x = b.x AND b.x = a.x"));
    }

    private static List<String> rules(String sql) throws UnsupportedSqlException {
        return new StaticAnalyzer().check(extract(sql)).stream().map(PlanFinding::ruleId).toList();
    }

    @Test
    void aStarStandsForEveryTable() throws Exception {
        assertEquals(List.of(new ColumnRef("a", ColumnRef.ALL), new ColumnRef("b", ColumnRef.ALL)),
                extract("SELECT * FROM a JOIN b ON a.x = b.x").projections());
    }

    @Test
    void theLongestStatementIsStillAccepted() throws Exception {
        String sql = "SELECT a FROM t WHERE a = 1";
        extract(sql + " ".repeat(SqlParserAdapter.MAX_SQL_LENGTH - sql.length()));
        rejected(sql + " ".repeat(SqlParserAdapter.MAX_SQL_LENGTH - sql.length() + 1));
    }
}
