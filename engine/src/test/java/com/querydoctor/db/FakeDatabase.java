package com.querydoctor.db;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Predicate;
import org.postgresql.PGConnection;

/**
 * A scripted JDBC connection, only for failures that a real server does not produce on request.
 * Whether the SQL itself is right is checked by the {@code *IT} tests against PostgreSQL.
 *
 * <p>An answer belongs to every statement that contains its text; the newest one counts. Besides SQL
 * there are the names COMMIT, ROLLBACK, SAVEPOINT, ROLLBACK TO, RELEASE, CANCEL, CLOSE and ABORT.
 */
public final class FakeDatabase {

    /** The rows of one statement, or its failure. */
    public interface Answer {
        List<Object[]> rows() throws SQLException;
    }

    private record Script(String part, Answer answer) {
    }

    private final Deque<Script> scripts = new ArrayDeque<>();
    private final List<String> log = new ArrayList<>();

    /** A healthy server with HypoPG. */
    public FakeDatabase() {
        rows("set_config", new Object[] {"x"});
        rows("pg_backend_pid", new Object[] {100});
        rows("server_version", new Object[] {"18.7"});
        rows("pg_extension", new Object[] {"1.4.6", "public"});
        rows("hypopg_reset", new Object[] {""});
    }

    public FakeDatabase on(String part, Answer answer) {
        scripts.addFirst(new Script(part, answer));
        return this;
    }

    public FakeDatabase rows(String part, Object[]... rows) {
        return on(part, () -> List.of(rows));
    }

    public FakeDatabase fail(String part, String state) {
        return on(part, () -> {
            throw new SQLException("driver-text", state);
        });
    }

    /** Everything that reached the server, without the time limits. */
    public List<String> log() {
        return log.stream().filter(line -> !line.startsWith("SET statement_timeout")).toList();
    }

    List<String> rawLog() {
        return log;
    }

    boolean ran(String part) {
        return log.stream().anyMatch(line -> line.contains(part));
    }

    /** A session that has not looked at the server yet. */
    public DatabaseSession session(Duration time) {
        return new DatabaseSession(connection(), System.nanoTime() + time.toNanos());
    }

    /** A session that is ready to work. Its log is empty. */
    public DatabaseSession ready() throws DatabaseException {
        DatabaseSession session = session(Duration.ofMinutes(1));
        session.initialize("public");
        log.clear();
        return session;
    }

    private List<Object[]> run(String sql, boolean needsAnswer) throws SQLException {
        log.add(sql);
        for (Script script : scripts) {
            if (sql.contains(script.part())) {
                return script.answer().rows();
            }
        }
        if (needsAnswer) {
            throw new AssertionError("no answer for: " + sql);
        }
        return List.of();
    }

    private Connection connection() {
        return proxy(Connection.class, (proxy, method, arguments) -> switch (method.getName()) {
            case "createStatement" -> statement(null);
            case "prepareStatement" -> statement((String) arguments[0]);
            case "commit" -> run("COMMIT", false);
            case "rollback" -> run(arguments == null ? "ROLLBACK" : "ROLLBACK TO", false);
            case "releaseSavepoint" -> run("RELEASE", false);
            case "setSavepoint" -> {
                run("SAVEPOINT", false);
                yield proxy(Savepoint.class, unexpected());
            }
            case "unwrap" -> proxy(PGConnection.class, (p, m, a) -> run("CANCEL", false));
            case "close" -> run("CLOSE", false);
            case "abort" -> run("ABORT", false);
            default -> throw new AssertionError("unexpected call: " + method);
        });
    }

    private Statement statement(String prepared) {
        return proxy(PreparedStatement.class, (proxy, method, arguments) -> switch (method.getName()) {
            case "setObject", "setEscapeProcessing", "close" -> null;
            case "execute" -> {
                run((String) arguments[0], false);
                yield false;
            }
            case "executeQuery" -> result(run(prepared == null ? (String) arguments[0] : prepared, true));
            default -> throw new AssertionError("unexpected call: " + method);
        });
    }

    private static ResultSet result(List<Object[]> rows) {
        int[] at = {-1};
        return proxy(ResultSet.class, (proxy, method, arguments) -> {
            if (method.getName().equals("next")) {
                return ++at[0] < rows.size();
            }
            if (method.getName().equals("close")) {
                return null;
            }
            Object value = rows.get(at[0])[(int) arguments[0] - 1];
            return switch (method.getName()) {
                case "getString" -> value == null ? null : value.toString();
                case "getInt" -> ((Number) value).intValue();
                case "getLong" -> ((Number) value).longValue();
                case "getBoolean" -> value;
                default -> throw new AssertionError("unexpected call: " + method);
            };
        });
    }

    private static InvocationHandler unexpected() {
        return (proxy, method, arguments) -> {
            throw new AssertionError("unexpected call: " + method);
        };
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(FakeDatabase.class.getClassLoader(), new Class<?>[] {type},
                (proxy, method, arguments) -> {
                    Object result = handler.invoke(proxy, method, arguments);
                    return method.getReturnType() == void.class ? null : result;
                }));
    }

    // ---- Helpers for the tests ----

    /** What EXPLAIN (FORMAT JSON) returns for one step. */
    static Object[] plan(double cost, String index) {
        return new Object[] {"[{\"Plan\": {\"Node Type\": \"Index Scan\", \"Startup Cost\": 0, \"Total Cost\": "
                + cost + ", \"Plan Rows\": 1" + (index == null ? "" : ", \"Index Name\": \"" + index + "\"") + "}}]"};
    }

    static long count(List<String> log, Predicate<String> which) {
        return log.stream().filter(which).count();
    }
}
