package com.querydoctor.db;

import com.querydoctor.db.DatabaseException.Kind;
import java.util.regex.Pattern;

/** Decides whether a database may be used for a benchmark, which builds real indexes in it (Table 3.12). */
public final class BenchmarkTarget {

    /** A benchmark database carries this comment, followed by its benchmark ID. */
    public static final String MARK = "querydoctor-benchmark:";

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    /** Advisory lock key that lets one benchmark at a time use a database ("QDBENCH"). */
    private static final long LOCK = 0x0051_4442_454E_4348L;

    private BenchmarkTarget() {
    }

    /**
     * Checks, before any change, that the session reaches a database made for this benchmark, as
     * its owner and not as a superuser. Then holds a lock until the session ends.
     */
    public static void verify(DatabaseSession session, String benchmarkId) throws DatabaseException {
        if (!ID.matcher(benchmarkId).matches()) {
            throw refused("The benchmark ID may only have letters, digits, '-' and '_', at most 64.");
        }
        record Target(String mark, boolean owner, boolean superuser, boolean standby) {
        }
        Target target = session.query("""
                SELECT pg_catalog.shobj_description(d.oid, 'pg_database'), d.datdba = r.oid, r.rolsuper,
                       pg_catalog.pg_is_in_recovery()
                FROM pg_catalog.pg_database d, pg_catalog.pg_roles r
                WHERE d.datname = pg_catalog.current_database() AND r.rolname = current_user""",
                row -> new Target(row.getString(1), row.getBoolean(2), row.getBoolean(3), row.getBoolean(4)))
                .get(0);
        if (target.mark() == null || !target.mark().startsWith(MARK)) {
            throw refused("This database is not a benchmark database, so no index is built in it. A benchmark "
                    + "database is a copy for testing, marked with COMMENT ON DATABASE name IS '" + MARK + "ID'.");
        }
        if (!target.mark().equals(MARK + benchmarkId)) {
            throw refused("The benchmark ID does not match the one of this database.");
        }
        if (target.superuser()) {
            throw refused("A benchmark must not run as a superuser. Use the role that owns the benchmark database.");
        }
        if (!target.owner()) {
            throw refused("The database user must own the benchmark database.");
        }
        if (target.standby()) {
            throw refused("The benchmark database is a read-only standby.");
        }
        if (!session.query("SELECT pg_catalog.pg_try_advisory_lock(?)", row -> row.getBoolean(1), LOCK).get(0)) {
            throw refused("Another benchmark is running on this database.");
        }
        session.commit();
    }

    static DatabaseException refused(String message) {
        return new DatabaseException(Kind.REFUSED, message);
    }
}
