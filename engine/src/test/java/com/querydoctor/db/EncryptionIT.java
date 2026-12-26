package com.querydoctor.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.DatabaseException.Kind;
import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Remote servers must prove who they are (Section 3.9). The network address of this computer counts as remote. */
class EncryptionIT {

    @TempDir
    private static Path folder;
    private static String address;
    private static PostgreSQLContainer plain;
    private static PostgreSQLContainer encrypted;

    @BeforeAll
    static void startServers() throws Exception {
        address = InetAddress.getLocalHost().getHostAddress();
        plain = new PostgreSQLContainer("postgres:18.7-bookworm").withPassword("pw");
        encrypted = new PostgreSQLContainer("postgres:18.7-bookworm").withPassword("pw");
        plain.start();
        encrypted.start();
        // A private authority, a certificate from it for this address, and a second, unrelated authority.
        ExecResult result = encrypted.execInContainer("bash", "-ec", """
                cd /var/lib/postgresql
                for ca in ca other; do
                  openssl req -x509 -newkey rsa:2048 -nodes -days 2 -keyout $ca.key -out $ca.crt -subj "/CN=$ca" \\
                    -addext basicConstraints=critical,CA:TRUE
                done
                openssl req -newkey rsa:2048 -nodes -keyout server.key -out server.csr -subj /CN=server
                echo "subjectAltName=IP:%s" > san
                openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key -days 2 -extfile san -out server.crt
                chown postgres server.key server.crt && chmod 600 server.key
                psql -U test -d test -c "ALTER SYSTEM SET ssl_cert_file = '/var/lib/postgresql/server.crt'" \\
                  -c "ALTER SYSTEM SET ssl_key_file = '/var/lib/postgresql/server.key'" \\
                  -c "ALTER SYSTEM SET ssl = on" -c "SELECT pg_reload_conf()"
                sleep 1
                """.formatted(address));
        assertEquals(0, result.getExitCode(), result.getStderr());
        for (String file : new String[] {"ca.crt", "other.crt"}) {
            encrypted.copyFileFromContainer("/var/lib/postgresql/" + file, folder.resolve(file).toString());
        }
    }

    @AfterAll
    static void stopServers() {
        plain.stop();
        encrypted.stop();
    }

    private static DatabaseSession open(PostgreSQLContainer server, String host, String certificate)
            throws DatabaseException {
        return new SessionManager().open(new ConnectionProfile("t", host, server.getMappedPort(5432), "test", "test",
                "pw", "public", Optional.ofNullable(certificate).map(c -> folder.resolve(c).toString())),
                Duration.ofSeconds(10));
    }

    private static void assertNotVerified(PostgreSQLContainer server, String host, String certificate) {
        DatabaseException e = assertThrows(DatabaseException.class, () -> open(server, host, certificate));
        assertEquals(Kind.CONNECTION, e.kind());
        assertTrue(e.getMessage().startsWith("The identity of the server could not be verified"), e.getMessage());
    }

    @Test
    void theRightAuthorityIsAccepted() throws Exception {
        try (DatabaseSession session = open(encrypted, address, "ca.crt")) {
            assertEquals(true, session.query("SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()",
                    row -> row.getBoolean(1)).get(0));
        }
    }

    @Test
    void everythingElseIsRefused() {
        assertNotVerified(encrypted, address, null); // Not a public authority.
        assertNotVerified(encrypted, address, "other.crt");
        assertNotVerified(encrypted, address, "missing.crt");
        assertNotVerified(encrypted, "127.0.0.2", "ca.crt"); // The certificate is for another address.
        assertNotVerified(plain, address, "ca.crt"); // No encryption at all.
    }

    @Test
    void thisComputerNeedsNoCertificate() throws Exception {
        open(plain, "localhost", null).close();
        open(encrypted, "localhost", null).close();
    }
}
