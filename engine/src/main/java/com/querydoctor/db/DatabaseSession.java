package com.querydoctor.db;

import com.querydoctor.db.DatabaseException.Kind;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.postgresql.PGConnection;

/**
 * One PostgreSQL session, used by one request in one read-only transaction. Closing it ends the
 * server process and with it every hypothetical index.
 */
public final class DatabaseSession implements AutoCloseable {

    /** Turns one row into an object. */
    interface Row<T> {
        T read(ResultSet row) throws SQLException;
    }

    private static final String QUERY_CANCELED = "57014";
    private static final int CLEANUP_ATTEMPTS = 3;

    private final Connection connection;
    private final long end;
    private volatile boolean cancelled;
    private int backendPid;
    private String serverVersion;
    private Optional<HypoPg> hypoPg = Optional.empty();

    /** The installed HypoPG extension; {@code schema} is already quoted. */
    public record HypoPg(String version, String schema) {
    }

    DatabaseSession(Connection connection, long end) {
        this.connection = connection;
        this.end = end;
    }

    void initialize(String quotedSchema) throws DatabaseException {
        // PostgreSQL always searches pg_catalog first, so nothing can stand in for a built-in operator.
        query("SELECT set_config('search_path', ?, false), set_config('standard_conforming_strings', 'on', false)",
                row -> null, quotedSchema);
        try {
            // Lets the server notice soon that the engine is gone, also in the middle of a statement.
            attempt(() -> query("SELECT set_config('client_connection_check_interval', '1000', false)", row -> null));
        } catch (DatabaseException e) {
            if (e.kind() != Kind.OTHER) {
                throw e;
            }
            // A server on Windows does not support this. The statement timeout still ends the session.
        }
        backendPid = currentBackend();
        serverVersion = query("SELECT current_setting('server_version')", row -> row.getString(1)).get(0);
        hypoPg = query("""
                SELECT e.extversion, quote_ident(n.nspname)
                FROM pg_catalog.pg_extension e JOIN pg_catalog.pg_namespace n ON n.oid = e.extnamespace
                WHERE e.extname = 'hypopg'""",
                row -> new HypoPg(row.getString(1), row.getString(2))).stream().findFirst();
    }

    public int backendPid() {
        return backendPid;
    }

    /** The server process that answers now. It must stay equal to {@link #backendPid()}. */
    int currentBackend() throws DatabaseException {
        return query("SELECT pg_catalog.pg_backend_pid()", row -> row.getInt(1)).get(0);
    }

    public String serverVersion() {
        return serverVersion;
    }

    public Optional<HypoPg> hypoPg() {
        return hypoPg;
    }

    <T> List<T> query(String sql, Row<T> reader, Object... arguments) throws DatabaseException {
        try {
            limitTime();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int i = 0; i < arguments.length; i++) {
                    statement.setObject(i + 1, arguments[i]);
                }
                return read(statement.executeQuery(), reader);
            }
        } catch (SQLException e) {
            throw translate(e);
        }
    }

    /**
     * The estimated plan as JSON. This never runs the statement. The text must come from
     * {@link com.querydoctor.parse.CheckedStatement}.
     */
    String explain(String plannableSql) throws DatabaseException {
        try {
            limitTime();
            try (Statement statement = connection.createStatement()) {
                statement.setEscapeProcessing(false); // Braces in the SQL are not JDBC escapes.
                return read(statement.executeQuery("EXPLAIN (FORMAT JSON) " + plannableSql),
                        row -> row.getString(1)).get(0);
            }
        } catch (SQLException e) {
            throw translate(e);
        }
    }

    /** Time and size of one run of a statement. */
    record Execution(long nanos, long rows) {
    }

    /**
     * Runs the statement and reads every row; the time covers both. Only for benchmark databases,
     * and the text must come from {@link com.querydoctor.parse.CheckedStatement}.
     */
    Execution run(String plannableSql) throws DatabaseException {
        try {
            limitTime();
            try (Statement statement = connection.createStatement()) {
                statement.setEscapeProcessing(false);
                long start = System.nanoTime();
                long rows = 0;
                try (ResultSet result = statement.executeQuery(plannableSql)) {
                    while (result.next()) {
                        rows++;
                    }
                }
                return new Execution(System.nanoTime() - start, rows);
            }
        } catch (OutOfMemoryError e) {
            throw tooLarge(); // The driver has closed the connection.
        } catch (SQLException e) {
            throw e.getCause() instanceof OutOfMemoryError ? tooLarge() : translate(e);
        }
    }

    /** The driver reads a whole result at once. Reading it in parts would change the plan and so the times. */
    private static DatabaseException tooLarge() {
        return new DatabaseException(Kind.OTHER,
                "The result of the statement is too large to time it. Try it with a LIMIT or fewer columns.");
    }

    /** Runs a statement without rows, such as CREATE INDEX on a benchmark database. */
    void execute(String sql) throws DatabaseException {
        try {
            limitTime();
            try (Statement statement = connection.createStatement()) {
                statement.setEscapeProcessing(false);
                statement.execute(sql);
            }
        } catch (SQLException e) {
            throw translate(e);
        }
    }

    void commit() throws DatabaseException {
        try {
            connection.commit();
        } catch (SQLException e) {
            throw translate(e);
        }
    }

    void rollback() throws DatabaseException {
        try {
            connection.rollback();
        } catch (SQLException e) {
            throw translate(e);
        }
    }

    /** Lets later transactions write, also when the role is read-only by default. */
    void allowWrites() throws DatabaseException {
        query("SELECT pg_catalog.set_config('default_transaction_read_only', 'off', false)", row -> null);
        commit();
    }

    /**
     * Runs one cleanup statement in a transaction of its own, also after a cancel or when time is up.
     * The server may deliver a cancel late, so that it stops the cleanup. Then the cleanup is repeated.
     *
     * @return false when it failed
     */
    boolean cleanUp(String sql) {
        for (int attempt = 1; ; attempt++) {
            Optional<SQLException> failure = tryCleanUp(sql);
            if (failure.isEmpty()) {
                return true;
            }
            boolean stopped = cancelled && QUERY_CANCELED.equals(failure.get().getSQLState());
            if (!stopped || attempt == CLEANUP_ATTEMPTS) {
                return false;
            }
        }
    }

    private Optional<SQLException> tryCleanUp(String sql) {
        try (Statement statement = connection.createStatement()) {
            connection.rollback();
            statement.execute("SET statement_timeout = 5000");
            statement.setEscapeProcessing(false);
            statement.execute(sql);
            connection.commit();
            return Optional.empty();
        } catch (SQLException e) {
            try {
                connection.rollback();
            } catch (SQLException ignored) {
                // The connection is lost; the next benchmark removes what is left.
            }
            return Optional.of(e);
        }
    }

    /** Some work in the session that may fail. */
    interface Work<T> {
        T run() throws DatabaseException;
    }

    /** Runs work that may fail. After a failure the session can still be used. */
    <T> T attempt(Work<T> work) throws DatabaseException {
        try {
            Savepoint before = connection.setSavepoint();
            try {
                T result = work.run();
                connection.releaseSavepoint(before);
                return result;
            } catch (DatabaseException e) {
                connection.rollback(before);
                throw e;
            }
        } catch (SQLException e) {
            throw translate(e);
        }
    }

    private static <T> List<T> read(ResultSet rows, Row<T> reader) throws SQLException {
        List<T> result = new ArrayList<>();
        while (rows.next()) {
            result.add(reader.read(rows));
        }
        return result;
    }

    /** Gives the next statement only the time that is left for the whole session. */
    private void limitTime() throws SQLException, DatabaseException {
        if (cancelled) {
            throw new DatabaseException(Kind.CANCELLED, "The analysis was cancelled.");
        }
        long left = (end - System.nanoTime()) / 1_000_000;
        if (left <= 0) {
            throw DatabaseException.timeout();
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET statement_timeout = " + Math.min(left, Integer.MAX_VALUE));
        }
    }

    /** May be called from any thread. Stops the running statement and refuses all later ones. */
    public void cancel() {
        cancelled = true;
        try {
            connection.unwrap(PGConnection.class).cancelQuery();
        } catch (SQLException e) {
            // The connection is gone already, so there is nothing left to stop.
        }
    }

    private DatabaseException translate(SQLException e) {
        if (cancelled) {
            return new DatabaseException(Kind.CANCELLED, "The analysis was cancelled.");
        }
        if (QUERY_CANCELED.equals(e.getSQLState()) || System.nanoTime() >= end) {
            return DatabaseException.timeout();
        }
        return DatabaseException.of(e);
    }

    /** Behind a connection pooler the server process lives on, so it must be left clean. */
    private void removeHypotheticalIndexes() {
        if (hypoPg.isEmpty()) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            connection.rollback();
            statement.execute("SET statement_timeout = 2000");
            statement.execute("SELECT " + hypoPg.get().schema() + ".hypopg_reset()");
            connection.rollback();
        } catch (SQLException e) {
            // The connection is closed next, which removes them in every other case.
        }
    }

    /** Never fails: a session that cannot be closed cleanly is discarded. */
    @Override
    public void close() {
        removeHypotheticalIndexes();
        try {
            connection.close();
        } catch (SQLException e) {
            try {
                connection.abort(Runnable::run);
            } catch (SQLException ignored) {
                // Nothing more can be done from this side.
            }
        }
    }
}
