package com.querydoctor.parse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.querydoctor.model.query.TypedParameter;
import java.util.List;
import net.sf.jsqlparser.statement.select.PlainSelect;
import org.junit.jupiter.api.Test;

class PlannableSqlTest {

    private static String plannable(String sql, TypedParameter... samples) throws UnsupportedSqlException {
        PlainSelect select = new SqlParserAdapter().parse(sql);
        return PlannableSql.of(select, List.of(samples));
    }

    @Test
    void placeholdersBecomeTypedConstants() throws Exception {
        assertEquals("SELECT o.a FROM t AS o JOIN u ON u.x = o.x "
                        + "WHERE o.a = 'it''s' AND o.b BETWEEN CAST('1' AS int) AND CAST('1' AS int) "
                        + "AND o.c = '$1' ORDER BY o.a DESC NULLS LAST LIMIT 5",
                plannable("SELECT o.a FROM t AS o JOIN u ON u.x = o.x WHERE o.a = $2 AND o.b BETWEEN $1 AND $1 "
                                + "AND o.c = '$1' ORDER BY o.a DESC NULLS LAST LIMIT 5",
                        new TypedParameter("int", "1"), new TypedParameter("text", "it's")));
    }

    @Test
    void aZeroCharacterIsRefusedBeforeItReachesTheDriver() {
        assertThrows(UnsupportedSqlException.class,
                () -> plannable("SELECT a FROM t WHERE a = $1", new TypedParameter("text", "a\0b")));
        assertThrows(UnsupportedSqlException.class, () -> plannable("SELECT a FROM t WHERE a = 'a\0b'"));
    }

    @Test
    void aTypeCannotCarrySql() {
        for (TypedParameter bad : List.of(new TypedParameter("int) OR (1=1", "1"),
                new TypedParameter("my_type", "1"), new TypedParameter("int", null))) {
            assertThrows(UnsupportedSqlException.class, () -> plannable("SELECT a FROM t WHERE a = $1", bad));
        }
    }

    @Test
    void withoutPlaceholdersTheStatementStaysAsItIs() throws Exception {
        assertEquals("SELECT a FROM t WHERE a = 1", plannable("SELECT a FROM t WHERE a = 1"));
    }
}
