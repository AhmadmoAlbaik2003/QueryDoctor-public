package com.querydoctor.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.db.TestDatabase;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/** Loads TPC-H data with scale factor 0.01 into the test server. */
class TpchCommandIT {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int load() {
        ConnectionProfile owner = TestDatabase.benchOwner();
        String[] args = {"tpch-load", "--host", owner.host(), "--port", String.valueOf(owner.port()),
            "--database", "tpch", "--user", owner.user(), "--scale", "0.01"};
        return EvalMain.run(args, owner.password(), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @Test
    void fillsTheTablesOnceAndCompletely() throws Exception {
        TestDatabase.admin("postgres", "CREATE DATABASE tpch OWNER qd_bench");
        String schema = Files.readString(Path.of("tpch", "schema.sql")).replaceAll("(?m)^\\\\set.*$", "");
        TestDatabase.admin("tpch", "SET ROLE qd_bench; " + schema);

        assertEquals(0, load(), err.toString(StandardCharsets.UTF_8));
        String log = out.toString(StandardCharsets.UTF_8);
        assertTrue(log.contains("lineitem 60175 rows") && log.contains("nation 25 rows"), log);
        try (Connection connection = TestDatabase.adminConnection("tpch");
                Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery("SELECT count(*), min(l_shipdate) FROM lineitem")) {
            row.next();
            assertEquals(60175, row.getLong(1));
            assertEquals("1992-01-04", row.getString(2));
        }

        assertEquals(1, load(), "the rows are there already");
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("could not be loaded"));
    }
}
