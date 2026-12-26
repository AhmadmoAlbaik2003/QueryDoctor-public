package com.querydoctor.db;

import java.sql.SQLException;

/**
 * A database problem in words that are safe to show and log. The text and cause of the driver
 * error are left out, because they can repeat SQL values. The SQLSTATE code is kept for support.
 */
public class DatabaseException extends Exception {

    public enum Kind { CONNECTION, LOGIN, TIMEOUT, CANCELLED, PERMISSION, REFUSED, OTHER }

    private final Kind kind;

    public DatabaseException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }

    public static DatabaseException timeout() {
        return new DatabaseException(Kind.TIMEOUT, "The analysis took longer than allowed.");
    }

    static DatabaseException of(SQLException e) {
        String state = e.getSQLState() == null ? "" : e.getSQLState();
        if (state.startsWith("28")) {
            return new DatabaseException(Kind.LOGIN, "The database refused the user name or password.");
        }
        if (state.startsWith("08") || state.equals("57P01") || state.equals("57P03")) {
            return new DatabaseException(Kind.CONNECTION, "The database cannot be reached or closed the connection.");
        }
        if (!state.equals("42501") && (state.startsWith("22") || state.startsWith("42"))) {
            return new DatabaseException(Kind.OTHER, "PostgreSQL cannot plan this statement (SQLSTATE " + state
                    + "). Run it in your usual SQL tool to see the full message.");
        }
        return switch (state) {
            case "3D000" -> new DatabaseException(Kind.CONNECTION, "The database in the profile does not exist.");
            case "53300" -> new DatabaseException(Kind.CONNECTION, "The database accepts no more connections.");
            case "42501" -> new DatabaseException(Kind.PERMISSION,
                    "The database user may not read a table or function that the analysis needs.");
            default -> new DatabaseException(Kind.OTHER, "The database reported an error (SQLSTATE " + state + ").");
        };
    }
}
