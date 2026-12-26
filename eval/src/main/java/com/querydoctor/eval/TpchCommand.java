package com.querydoctor.eval;

import com.querydoctor.db.ConnectionProfile;
import io.trino.tpch.TpchEntity;
import io.trino.tpch.TpchTable;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Properties;
import org.postgresql.PGConnection;
import org.postgresql.copy.CopyIn;

/** Fills the tables of {@code eval/tpch/schema.sql} with TPC-H data, made by a Java port of the official dbgen. */
final class TpchCommand {

    private static final int BUFFER = 1 << 16;

    private TpchCommand() {
    }

    static int run(Options options, String password, PrintStream out) throws IOException {
        double scale = Double.parseDouble(options.one("--scale", "1"));
        if (!(scale > 0)) {
            throw new IllegalArgumentException("--scale must be above 0.");
        }
        ConnectionProfile profile = options.profile(password);
        Properties login = new Properties();
        login.setProperty("user", profile.user());
        login.setProperty("password", password);
        String url = "jdbc:postgresql://" + profile.host() + ":" + profile.port() + "/" + profile.database();
        try (Connection connection = DriverManager.getConnection(url, login)) {
            connection.setAutoCommit(false); // All tables or none.
            for (TpchTable<?> table : TpchTable.getTables()) {
                out.printf(Locale.ROOT, "%s %d rows%n", table.getTableName(), copy(connection, table, scale));
            }
            connection.commit();
            connection.setAutoCommit(true); // VACUUM cannot run in a transaction.
            try (Statement statement = connection.createStatement()) {
                statement.execute("VACUUM (ANALYZE)");
            }
            return 0;
        } catch (SQLException e) {
            throw new IOException("The TPC-H data could not be loaded: " + e.getMessage(), e);
        }
    }

    private static <E extends TpchEntity> long copy(Connection connection, TpchTable<E> table, double scale)
            throws SQLException {
        CopyIn copy = connection.unwrap(PGConnection.class).getCopyAPI()
                .copyIn("COPY " + table.getTableName() + " FROM STDIN (DELIMITER '|')");
        StringBuilder lines = new StringBuilder();
        for (E row : table.createGenerator(scale, 1, 1)) {
            lines.append(line(row)).append('\n');
            if (lines.length() >= BUFFER) {
                send(copy, lines);
            }
        }
        send(copy, lines);
        return copy.endCopy();
    }

    /** dbgen ends every line with one delimiter more than COPY expects. */
    static String line(TpchEntity row) {
        String line = row.toLine();
        return line.endsWith("|") ? line.substring(0, line.length() - 1) : line;
    }

    private static void send(CopyIn copy, StringBuilder lines) throws SQLException {
        byte[] bytes = lines.toString().getBytes(StandardCharsets.UTF_8);
        copy.writeToCopy(bytes, 0, bytes.length);
        lines.setLength(0);
    }
}
