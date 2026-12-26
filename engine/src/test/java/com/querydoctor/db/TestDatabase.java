package com.querydoctor.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A throwaway PostgreSQL for the integration tests, shared by all of them and removed at the end.
 * It uses the image from {@code db/}: run {@code docker compose build} there once.
 */
public final class TestDatabase {

    private static final String PASSWORD = "test-reader";
    private static final String BENCH_PASSWORD = "test-bench";
    public static final String BENCH_ID = "it-test";

    private static final PostgreSQLContainer SERVER = new PostgreSQLContainer(
            DockerImageName.parse("querydoctor-db:18").asCompatibleSubstituteFor("postgres"))
            .withUsername("postgres")
            .withEnv("QD_READER_PASSWORD", PASSWORD)
            .withEnv("QD_DATABASES", "qd_small:100000 qd_plain:10000")
            .withEnv("QD_BENCH_PASSWORD", BENCH_PASSWORD)
            .withEnv("QD_BENCH_DATABASES", "qd_bench:100000")
            .withEnv("QD_BENCH_ID", BENCH_ID)
            .withStartupTimeout(Duration.ofMinutes(3));

    static {
        SERVER.start();
    }

    private TestDatabase() {
    }

    public static ConnectionProfile reader(String database) {
        return profile(SERVER.getHost(), SERVER.getMappedPort(5432), database, PASSWORD);
    }

    /** The owner of the benchmark database qd_bench. */
    public static ConnectionProfile benchOwner() {
        return new ConnectionProfile("bench", SERVER.getHost(), SERVER.getMappedPort(5432), "qd_bench", "qd_bench",
                BENCH_PASSWORD, "public");
    }

    /** The administrator, a superuser. */
    public static ConnectionProfile superuser(String database) {
        return new ConnectionProfile("admin", SERVER.getHost(), SERVER.getMappedPort(5432), database, "postgres",
                SERVER.getPassword(), "public");
    }

    static ConnectionProfile profile(String host, int port, String database, String password) {
        return new ConnectionProfile("test", host, port, database, "qd_reader", password, "public");
    }

    static DatabaseSession open(String database) throws DatabaseException {
        return new SessionManager().open(reader(database), Duration.ofSeconds(30));
    }

    /** Runs SQL as the administrator of the throwaway server. */
    public static void admin(String database, String... statements) throws SQLException {
        try (Connection connection = adminConnection(database);
                Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    public static Connection adminConnection(String database) throws SQLException {
        String url = "jdbc:postgresql://" + SERVER.getHost() + ":" + SERVER.getMappedPort(5432) + "/" + database;
        return DriverManager.getConnection(url, "postgres", SERVER.getPassword());
    }
}
