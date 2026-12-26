package com.querydoctor.db;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.querydoctor.db.DatabaseException.Kind;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Connects with the real driver to a server that only plays the start of the PostgreSQL protocol. */
@Timeout(30)
class SessionManagerTest {

    private static final int SSL_REQUEST = 80_877_103;

    /** What the server says after the driver has introduced itself. */
    private interface Reply {
        void send(DataOutputStream out) throws IOException;
    }

    /** Has no encryption and gives the same reply to everyone. */
    private static final class Server implements AutoCloseable {
        private final ServerSocket socket;
        final AtomicInteger clients = new AtomicInteger();

        Server(String address, Reply reply) throws IOException {
            socket = new ServerSocket(0, 10, InetAddress.getByName(address));
            Thread thread = new Thread(() -> {
                while (!socket.isClosed()) {
                    try (Socket client = socket.accept()) {
                        clients.incrementAndGet();
                        answer(client, reply);
                    } catch (IOException e) {
                        // The client or the test has ended.
                    }
                }
            });
            thread.setDaemon(true);
            thread.start();
        }

        private static void answer(Socket client, Reply reply) throws IOException {
            DataInputStream in = new DataInputStream(client.getInputStream());
            DataOutputStream out = new DataOutputStream(client.getOutputStream());
            while (true) {
                byte[] message = in.readNBytes(in.readInt() - 4);
                if (message.length == 4 && ByteBuffer.wrap(message).getInt() == SSL_REQUEST) {
                    out.write('N');
                    out.flush();
                } else {
                    reply.send(out);
                    out.flush();
                    in.readAllBytes(); // Until the driver hangs up.
                    return;
                }
            }
        }

        ConnectionProfile profile(String host, String password) {
            return new ConnectionProfile("p", host, socket.getLocalPort(), "d", "u", password, "public");
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    private static Reply error(String state) {
        return out -> {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            for (String field : new String[] {"SFATAL", "VFATAL", "C" + state, "Mhidden-detail"}) {
                body.write(field.getBytes(UTF_8));
                body.write(0);
            }
            body.write(0);
            out.write('E');
            out.writeInt(4 + body.size());
            out.write(body.toByteArray());
        };
    }

    private static DatabaseException failure(ConnectionProfile profile, int seconds) {
        DatabaseException e = assertThrows(DatabaseException.class,
                () -> new SessionManager().open(profile, Duration.ofSeconds(seconds)));
        assertFalse(e.getMessage().contains("hidden"), e.getMessage());
        return e;
    }

    @ParameterizedTest
    @CsvSource({"28P01, LOGIN", "3D000, CONNECTION", "53300, CONNECTION", "57P03, CONNECTION"})
    void aRefusalIsExplained(String state, Kind kind) throws Exception {
        try (Server server = new Server("127.0.0.1", error(state))) {
            assertEquals(kind, failure(server.profile("localhost", "hidden-password"), 10).kind());
        }
    }

    @Test
    void aMissingPasswordIsNamed() throws Exception {
        Reply askForPassword = out -> {
            byte[] method = "SCRAM-SHA-256\0\0".getBytes(UTF_8);
            out.write('R');
            out.writeInt(8 + method.length);
            out.writeInt(10); // The usual kind of password check.
            out.write(method);
        };
        try (Server server = new Server("127.0.0.1", askForPassword)) {
            DatabaseException e = failure(server.profile("localhost", ""), 10);
            assertEquals(Kind.LOGIN, e.kind());
            assertEquals("The database asks for a password.", e.getMessage());
        }
    }

    @Test
    void aServerThatNeverAnswersEndsInATimeout() throws Exception {
        try (Server server = new Server("127.0.0.1", out -> { })) {
            long start = System.nanoTime();
            DatabaseException e = failure(server.profile("localhost", "x"), 1);
            assertEquals(Kind.TIMEOUT, e.kind());
            assertTrue(System.nanoTime() - start < 5_000_000_000L);
        }
    }

    /** 127.0.0.2 also reaches this computer, but only the three known names count as local. */
    @Test
    void aRemoteServerWithoutEncryptionGetsNoPassword() throws Exception {
        Reply neverReached = out -> {
            throw new AssertionError("the driver went on without encryption");
        };
        try (Server server = new Server("127.0.0.2", neverReached)) {
            DatabaseException e = failure(server.profile("127.0.0.2", "hidden-password"), 10);
            assertEquals(Kind.CONNECTION, e.kind());
            assertTrue(e.getMessage().startsWith("The identity of the server could not be verified"), e.getMessage());
            assertTrue(server.clients.get() > 0);
        }
    }

    @Test
    void anIpv6AddressIsReached() throws Exception {
        try (Server server = new Server("::1", error("3D000"))) {
            assertEquals("The database in the profile does not exist.",
                    failure(server.profile("::1", "x"), 10).getMessage());
            assertTrue(server.clients.get() > 0);
        }
    }

    // ---- Profiles ----

    @ParameterizedTest
    @ValueSource(strings = {"localhost", "LocalHost", "127.0.0.1", "::1"})
    void thisComputerIsLocal(String host) {
        assertFalse(profile(host).isRemote());
    }

    @ParameterizedTest
    @ValueSource(strings = {"db.example.com", "10.0.0.5", "localhost.example.com", "127.0.0.1.example.com", "::2"})
    void everythingElseIsRemote(String host) {
        assertTrue(profile(host).isRemote());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "a b", "a/b", "a?sslmode=disable", "a&b", "a,b", "a@b", "a\nb", "[::1]", "a%b"})
    void aHostCannotCarryAnythingElse(String host) {
        assertThrows(IllegalArgumentException.class, () -> profile(host));
    }

    @Test
    void theTextOfAProfileTellsNothing() {
        assertEquals("ConnectionProfile[id=p]", profile("db.example.com").toString());
    }

    private static ConnectionProfile profile(String host) {
        return new ConnectionProfile("p", host, 5432, "d", "u", "hidden-password", "public");
    }
}
