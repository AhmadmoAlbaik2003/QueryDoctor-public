package com.querydoctor.db;

import com.querydoctor.db.DatabaseException.Kind;
import com.querydoctor.model.query.SqlIdentifiers;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import org.postgresql.ds.PGSimpleDataSource;
import org.postgresql.ssl.DefaultJavaSSLFactory;

/**
 * The only class that opens connections for an analysis. Every request gets its own session, so
 * settings and hypothetical indexes can never reach another request (Section 2.8).
 */
public final class SessionManager {

    private static final int CONNECT_SECONDS = 10;

    /**
     * Opens a read-only session.
     *
     * @param timeLimit time allowed for everything the session does, connecting included
     */
    public DatabaseSession open(ConnectionProfile profile, Duration timeLimit) throws DatabaseException {
        return open(profile, timeLimit, true);
    }

    /**
     * Opens a session that may write, for a benchmark database only. Check the database with
     * {@link BenchmarkTarget#verify} before any change.
     */
    public DatabaseSession openForBenchmark(ConnectionProfile profile, Duration timeLimit) throws DatabaseException {
        return open(profile, timeLimit, false);
    }

    private DatabaseSession open(ConnectionProfile profile, Duration timeLimit, boolean readOnly)
            throws DatabaseException {
        long end = System.nanoTime() + timeLimit.toNanos();
        Connection connection;
        try {
            connection = dataSource(profile, timeLimit).getConnection();
        } catch (SQLException e) {
            if (System.nanoTime() >= end) {
                throw new DatabaseException(Kind.TIMEOUT, "The database did not answer in time.");
            }
            throw explain(e, profile);
        }
        DatabaseSession session = new DatabaseSession(connection, end);
        try {
            connection.setReadOnly(readOnly);
            connection.setAutoCommit(false);
            session.initialize(SqlIdentifiers.quote(profile.schema()));
            if (!readOnly) {
                session.allowWrites();
            }
            return session;
        } catch (SQLException e) {
            session.close();
            throw DatabaseException.of(e);
        } catch (DatabaseException e) {
            session.close();
            throw e;
        }
    }

    /** The driver reports these two problems like any other lost connection. */
    private static DatabaseException explain(SQLException e, ConnectionProfile profile) {
        boolean rejected = "08004".equals(e.getSQLState());
        if (rejected && profile.password().isEmpty()) {
            return new DatabaseException(Kind.LOGIN, "The database asks for a password.");
        }
        if (profile.isRemote() && (rejected || "08006".equals(e.getSQLState()))) {
            return new DatabaseException(Kind.CONNECTION, "The identity of the server could not be verified. A remote "
                    + "server needs encryption and a valid certificate for this host name. If the certificate "
                    + "comes from a private authority, add its root certificate file to the connection.");
        }
        return DatabaseException.of(e);
    }

    private static PGSimpleDataSource dataSource(ConnectionProfile profile, Duration timeLimit) {
        int seconds = (int) Math.max(1, timeLimit.toSeconds());
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setServerNames(new String[] {profile.host()});
        source.setPortNumbers(new int[] {profile.port()});
        source.setDatabaseName(profile.database());
        source.setUser(profile.user());
        source.setPassword(profile.password());
        source.setApplicationName("QueryDoctor");
        source.setSslMode(profile.isRemote() ? "verify-full" : "prefer");
        if (profile.rootCertificate().isPresent()) {
            source.setSslRootCert(profile.rootCertificate().get());
        } else if (profile.isRemote()) {
            source.setSslfactory(DefaultJavaSSLFactory.class.getName()); // Trusts the public authorities.
        }
        source.setConnectTimeout(Math.min(CONNECT_SECONDS, seconds));
        source.setLoginTimeout(Math.min(CONNECT_SECONDS, seconds));
        // Ends a wait when the server or network dies and no statement timeout can arrive.
        source.setSocketTimeout(seconds + 5);
        return source;
    }
}
