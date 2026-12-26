package com.querydoctor.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.DatabaseException.Kind;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/** What a session does when the server fails at a bad moment. */
class DatabaseSessionTest {

    private final FakeDatabase server = new FakeDatabase();

    private static void assertKind(Kind kind, Executable work) {
        assertEquals(kind, assertThrows(DatabaseException.class, work).kind());
    }

    // ---- Start ----

    @Test
    void aServerWithoutTheConnectionCheckIsAccepted() throws Exception {
        server.fail("client_connection_check_interval", "22023");
        DatabaseSession session = server.ready();
        assertEquals("18.7", session.serverVersion());
        assertEquals(100, session.backendPid());
        assertEquals(Optional.of(new DatabaseSession.HypoPg("1.4.6", "public")), session.hypoPg());
    }

    @Test
    void aConnectionLostDuringTheStartIsNotIgnored() {
        server.fail("client_connection_check_interval", "08006");
        assertKind(Kind.CONNECTION, server::ready);
    }

    // ---- Time and cancel ----

    @Test
    void everyStatementGetsOnlyTheTimeThatIsLeft() throws Exception {
        server.session(Duration.ofSeconds(5)).execute("X");
        String limit = server.rawLog().get(0);
        assertTrue(limit.startsWith("SET statement_timeout = "), limit);
        int millis = Integer.parseInt(limit.substring(limit.lastIndexOf(' ') + 1));
        assertTrue(millis > 0 && millis <= 5_000, limit);
        assertEquals("X", server.rawLog().get(1));
    }

    @Test
    void whenTheTimeIsOverNothingIsSent() {
        DatabaseSession session = server.session(Duration.ZERO);
        assertKind(Kind.TIMEOUT, () -> session.query("SELECT 1", row -> null));
        assertKind(Kind.TIMEOUT, () -> session.explain("SELECT 1"));
        assertKind(Kind.TIMEOUT, () -> session.run("SELECT 1"));
        assertKind(Kind.TIMEOUT, () -> session.execute("SELECT 1"));
        assertEquals(List.of(), server.rawLog());
    }

    @Test
    void afterACancelNothingIsSent() throws Exception {
        DatabaseSession session = server.ready();
        session.cancel();
        assertKind(Kind.CANCELLED, () -> session.execute("X"));
        assertEquals(List.of("CANCEL"), server.log());
    }

    @Test
    void aCancelOfALostConnectionIsNoError() throws Exception {
        server.fail("CANCEL", "08006");
        DatabaseSession session = server.ready();
        session.cancel();
        assertKind(Kind.CANCELLED, session::currentBackend);
    }

    /** The server reports 57014 both for a cancel and for the time limit. */
    @Test
    void aStoppedStatementIsACancelOnlyWhenTheUserAskedForIt() throws Exception {
        DatabaseSession session = server.fail("SLOW", "57014").ready();
        assertKind(Kind.TIMEOUT, () -> session.execute("SLOW"));

        DatabaseSession[] cancelled = new DatabaseSession[1];
        server.on("BLOCKED", () -> {
            cancelled[0].cancel(); // Arrives while the statement runs.
            throw new SQLException("driver-text", "08006");
        });
        cancelled[0] = server.ready();
        assertKind(Kind.CANCELLED, () -> cancelled[0].execute("BLOCKED"));
    }

    // ---- Transactions ----

    @Test
    void aFailedAttemptIsRolledBackAndTheSessionGoesOn() throws Exception {
        DatabaseSession session = server.fail("BROKEN", "42P01").ready();
        assertKind(Kind.OTHER, () -> session.attempt(() -> {
            session.execute("BROKEN");
            return null;
        }));
        assertEquals(List.of("SAVEPOINT", "BROKEN", "ROLLBACK TO"), server.log());
        assertEquals("done", session.attempt(() -> "done"));
        assertEquals("RELEASE", server.log().getLast());
    }

    @Test
    void failuresOfTheTransactionItselfAreTranslated() throws Exception {
        DatabaseSession session = server.ready();
        server.fail("COMMIT", "08006").fail("ROLLBACK", "08006").fail("SAVEPOINT", "08006");
        assertKind(Kind.CONNECTION, session::commit);
        assertKind(Kind.CONNECTION, session::rollback);
        assertKind(Kind.CONNECTION, () -> session.attempt(() -> null));
    }

    // ---- Clean-up ----

    @Test
    void cleaningUpWorksAfterACancelAndWithoutTimeLeft() {
        DatabaseSession session = server.session(Duration.ZERO);
        session.cancel();
        assertTrue(session.cleanUp("DROP INDEX x"));
        assertEquals(List.of("CANCEL", "ROLLBACK", "SET statement_timeout = 5000", "DROP INDEX x", "COMMIT"),
                server.rawLog());
    }

    @Test
    void aCancelThatArrivesDuringTheCleanUpDoesNotStopIt() throws Exception {
        int[] stops = {1};
        server.on("DROP INDEX", () -> {
            if (stops[0]-- > 0) {
                throw new SQLException("driver-text", "57014");
            }
            return List.of();
        });
        DatabaseSession session = server.ready();
        session.cancel();
        assertTrue(session.cleanUp("DROP INDEX x"));
        assertEquals(List.of("CANCEL", "ROLLBACK", "DROP INDEX x", "ROLLBACK", "ROLLBACK", "DROP INDEX x", "COMMIT"),
                server.log());

        stops[0] = 99; // It does not try for ever.
        assertFalse(session.cleanUp("DROP INDEX x"));
        assertEquals(96, stops[0]);
    }

    @Test
    void aCleanUpThatTakesTooLongIsNotRepeated() throws Exception {
        assertFalse(server.fail("DROP INDEX", "57014").ready().cleanUp("DROP INDEX x"));
        assertEquals(1, FakeDatabase.count(server.log(), line -> line.startsWith("DROP INDEX")));
    }

    @Test
    void aFailedCleanUpIsReportedAndNeverThrows() throws Exception {
        assertFalse(server.fail("DROP INDEX", "55P03").ready().cleanUp("DROP INDEX x"));
        assertEquals("ROLLBACK", server.log().getLast());
        DatabaseSession lost = server.ready();
        server.fail("ROLLBACK", "08006");
        assertFalse(lost.cleanUp("DROP INDEX x"));
    }

    @Test
    void closingRemovesHypotheticalIndexesFirst() throws Exception {
        server.ready().close();
        assertEquals(List.of("ROLLBACK", "SELECT public.hypopg_reset()", "ROLLBACK", "CLOSE"), server.log());
    }

    @Test
    void closingWithoutHypoPgAsksForNothing() throws Exception {
        server.rows("pg_extension").ready().close();
        assertEquals(List.of("CLOSE"), server.log());
    }

    @Test
    void closingNeverFails() throws Exception {
        server.fail("hypopg_reset", "XX000").ready().close();
        assertEquals("CLOSE", server.log().getLast());
        server.fail("CLOSE", "08006").ready().close();
        assertEquals("ABORT", server.log().getLast());
        server.fail("ABORT", "08006").ready().close();
        assertEquals("ABORT", server.log().getLast());
    }
}
