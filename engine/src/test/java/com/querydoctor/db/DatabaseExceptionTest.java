package com.querydoctor.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.DatabaseException.Kind;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DatabaseExceptionTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "28000 | LOGIN      | refused the user name or password",
            "28P01 | LOGIN      | refused the user name or password",
            "08000 | CONNECTION | cannot be reached or closed",
            "08006 | CONNECTION | cannot be reached or closed",
            "57P01 | CONNECTION | cannot be reached or closed", // An administrator ended the session.
            "57P03 | CONNECTION | cannot be reached or closed", // The server is starting up.
            "3D000 | CONNECTION | does not exist",
            "53300 | CONNECTION | accepts no more connections",
            "42501 | PERMISSION | may not read",                // Not "cannot plan", though it starts with 42.
            "42P01 | OTHER      | cannot plan this statement (SQLSTATE 42P01)",
            "22P02 | OTHER      | cannot plan this statement (SQLSTATE 22P02)",
            "57P02 | OTHER      | reported an error (SQLSTATE 57P02)",
            "XX000 | OTHER      | reported an error (SQLSTATE XX000)"})
    void everyStateHasItsKindAndWords(String state, Kind kind, String words) {
        DatabaseException e = DatabaseException.of(new SQLException("secret", state));
        assertEquals(kind, e.kind());
        assertTrue(e.getMessage().contains(words), e.getMessage());
    }

    @Test
    void anErrorWithoutAStateIsStillExplained() {
        DatabaseException e = DatabaseException.of(new SQLException("secret"));
        assertEquals(Kind.OTHER, e.kind());
        assertTrue(e.getMessage().startsWith("The database reported an error"), e.getMessage());
    }

    @Test
    void theTextOfTheDriverIsNeverKept() {
        SQLException driver = new SQLException("Key (email)=(secret) exists", "23505", new Exception("secret too"));
        DatabaseException e = DatabaseException.of(driver);
        StringWriter trace = new StringWriter();
        e.printStackTrace(new PrintWriter(trace));
        assertFalse(trace.toString().contains("secret"), trace.toString());
        assertNull(e.getCause());
    }
}
