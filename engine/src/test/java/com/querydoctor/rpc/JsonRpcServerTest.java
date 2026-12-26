package com.querydoctor.rpc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.querydoctor.db.ConnectionProfile;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The protocol without a database: port 1 refuses every connection. */
@Timeout(60)
class JsonRpcServerTest {

    private static final String SQL = "SELECT id FROM t WHERE s <> 'hidden-value' LIMIT 1";

    private final ByteArrayOutputStream log = new ByteArrayOutputStream();
    private Socket connection;
    private CompletableFuture<Integer> exitCode;
    private TestClient client;

    @BeforeEach
    void startServer() throws Exception {
        // A local socket stands in for the standard streams. Java's pipes fail when a writing thread ends.
        Socket serverSide;
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            connection = new Socket(listener.getInetAddress(), listener.getLocalPort());
            serverSide = listener.accept();
        }
        client = new TestClient(connection.getInputStream(), connection.getOutputStream());
        JsonRpcServer server = new JsonRpcServer(
                serverSide.getInputStream(), serverSide.getOutputStream(), new PrintStream(log), "test");
        exitCode = CompletableFuture.supplyAsync(() -> {
            try (serverSide) {
                return server.run();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    @AfterEach
    void stopServer() throws Exception {
        if (!exitCode.isDone()) {
            connection.shutdownOutput();
        }
        exitCode.get(20, TimeUnit.SECONDS);
        connection.close();
    }

    private static ConnectionProfile profile(int port) {
        return new ConnectionProfile("p", "127.0.0.1", port, "d", "u", "hidden-password", "public");
    }

    private void assertError(int code) throws Exception {
        assertError(code, "");
    }

    private void assertError(int code, String text) throws Exception {
        JsonNode reply = client.reply();
        assertEquals(code, reply.path("error").path("code").asInt(), reply.toString());
        assertTrue(reply.path("error").path("message").asText().contains(text), reply.toString());
        assertFalse(reply.has("result"));
    }

    /** The server still answers after whatever happened before. */
    private void assertAlive() throws Exception {
        client.request("alive", "nothing", null);
        JsonNode reply = client.reply();
        assertEquals("alive", reply.path("id").asText(), reply.toString());
    }

    // ---- Start and end ----

    @Test
    void initializeChecksTheVersion() throws Exception {
        client.request(1, "analysis/run", TestClient.analysis(profile(1), SQL));
        assertError(RpcException.NOT_INITIALIZED);
        client.request(2, "initialize", TestClient.JSON.createObjectNode().put("protocolVersion", 99));
        assertError(RpcException.WRONG_PROTOCOL_VERSION, "Install matching versions");
        client.request(3, "connection/test", TestClient.profile(profile(1)));
        assertError(RpcException.NOT_INITIALIZED);
        client.initialize();
        client.request(4, "connection/test", TestClient.profile(profile(1)));
        assertError(RpcException.NO_CONNECTION, "cannot be reached");
    }

    @Test
    void theServerEndsWithTheStream() throws Exception {
        connection.shutdownOutput();
        assertEquals(0, exitCode.get(5, TimeUnit.SECONDS));
    }

    // ---- Analysis ----

    @Test
    void anAnalysisSendsProgressAndThenTheReport() throws Exception {
        client.initialize();
        client.request("a", "analysis/run", TestClient.analysis(profile(1), SQL));
        JsonNode reply = client.reply();
        JsonNode report = reply.path("result");

        assertEquals("a", reply.path("id").asText());
        assertEquals(List.of("VALIDATE", "CHECK_SQL_RULES", "CONNECT"), client.progress);
        assertEquals("r1", report.path("requestId").asText());
        assertEquals(7, report.path("documentVersion").asInt());
        assertEquals("PARTIAL", report.path("status").asText());
        assertEquals("NotEqualCondition", report.path("findings").path(1).path("ruleId").asText());
        JsonNode source = report.path("findings").path(1).path("sources").path(0);
        assertEquals("s <> 'hidden-value'", SQL.substring(source.path("start").asInt(), source.path("end").asInt()));
        assertFalse(report.has("baseline"));
        assertFalse(report.has("database"));

        String everything = reply + log.toString();
        assertFalse(everything.contains("hidden"), everything);
        assertTrue(log.toString().startsWith("analysis/run PARTIAL "), log.toString());
    }

    @Test
    void anUnsupportedStatementIsAResultAndNotAnError() throws Exception {
        client.initialize();
        client.request(1, "analysis/run", TestClient.analysis(profile(1), "DELETE FROM t"));
        JsonNode report = client.reply().path("result");
        assertEquals("UNSUPPORTED", report.path("status").asText());
        assertTrue(report.path("problem").path("message").asText().contains("Only SELECT"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "sql             | 5",
            "sql             | null",
            "requestId       | null",
            "documentVersion | '1'",
            "documentVersion | -1",
            "profile         | 'x'",
            "savedPlan       | {}",
            "parameters      | {}",
            "parameters      | [{'type':'int','value':5}]",
            "options         | []",
            "options         | {'plannerCallBudget':1000}",
            "options         | {'deadlineSeconds':0.5}"})
    void wrongParametersAreNamed(String field, String value) throws Exception {
        client.initialize();
        ObjectNode params = TestClient.analysis(profile(1), SQL);
        params.set(field, TestClient.JSON.readTree(value.replace('\'', '"')));
        client.request(1, "analysis/run", params);
        assertError(RpcException.INVALID_PARAMS, "The field ");
        assertAlive();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a/b", "h:1/d?sslmode=disable&x=", "a,b", "a b", "h%20"})
    void aHostCannotChangeTheConnectionSettings(String host) throws Exception {
        client.initialize();
        ObjectNode params = TestClient.profile(profile(1));
        ((ObjectNode) params.get("profile")).put("host", host);
        client.request(1, "connection/test", params);
        assertError(RpcException.INVALID_PARAMS, "plain host name");
    }

    // ---- Several requests ----

    @Test
    void theNumberOfRequestsIsLimitedAndTheReaderStaysFree() throws Exception {
        client.initialize();
        // This server accepts connections but never answers, so the requests keep waiting.
        try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
            for (int id = 1; id <= ActiveRequests.MAX_ACTIVE; id++) {
                client.request(id, "connection/test", TestClient.profile(profile(silent.getLocalPort())));
            }
            client.request(1, "connection/test", TestClient.profile(profile(1)));
            assertError(RpcException.INVALID_REQUEST, "still running");
            client.request(9, "connection/test", TestClient.profile(profile(1)));
            assertError(RpcException.TOO_MANY_REQUESTS);
            client.cancel(1); // Allowed for every request, even one that cannot be interrupted yet.
            client.cancel("unknown");
            assertAlive();
        }
        for (int id = 1; id <= ActiveRequests.MAX_ACTIVE; id++) {
            assertError(RpcException.NO_CONNECTION);
        }
        client.request(1, "connection/test", TestClient.profile(profile(1)));
        assertError(RpcException.NO_CONNECTION); // The places are free again.
    }

    // ---- Broken input ----

    @Test
    void brokenMessagesGetAnErrorAndTheNextOneWorks() throws Exception {
        client.initialize();
        for (String json : List.of("{", "", "{} {}", "[".repeat(5000), "\0{\0\0")) {
            client.sendJson(json);
            assertTrue(client.reply().path("error").path("code").asInt() <= RpcException.INVALID_REQUEST);
        }
        for (String json : List.of("[]", "5", "{}", "{\"jsonrpc\":\"1.0\",\"id\":1,\"method\":\"x\"}",
                "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"x\"}", "{\"jsonrpc\":\"2.0\",\"id\":1}",
                "{\"jsonrpc\":\"2.0\",\"id\":{},\"method\":\"x\"}")) {
            client.sendJson(json);
            assertError(RpcException.INVALID_REQUEST);
        }
        client.request(1, "unknown", null);
        assertError(RpcException.METHOD_NOT_FOUND);
        client.sendJson("{\"jsonrpc\":\"2.0\",\"method\":\"unknown/notification\"}"); // Gets no reply.
        client.sendJson("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":null}"); // Neither does this.
        assertAlive();
    }

    @Test
    void anOversizedMessageIsSkipped() throws Exception {
        int size = MessageStream.MAX_BODY + 1;
        client.sendBytes("Content-Length: " + size + "\r\n\r\n");
        for (int sent = 0; sent < size; sent += 4096) {
            client.sendBytes("x".repeat(Math.min(4096, size - sent)));
        }
        assertError(RpcException.INVALID_REQUEST, "larger than");
        assertAlive();
    }

    @Test
    void headersMayVaryAsInHttp() throws Exception {
        String json = "{\"jsonrpc\":\"2.0\",\"id\":\"ä\",\"method\":\"x\"}"; // ä takes two bytes.
        client.sendBytes("content-type: application/vscode-jsonrpc; charset=utf-8\r\ncontent-length:"
                + (json.length() + 1) + "\r\n\r\n" + json);
        assertEquals("ä", client.reply().path("id").asText());
        assertAlive();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Content-Length: -5\r\n\r\n", "Content-Length: many\r\n\r\n", "Content-Length\r\n\r\n",
        "Other: 1\r\n\r\n", "Content-Length: 99999999999999999999\r\n\r\n"})
    void anUnreadableHeaderEndsTheServer(String header) throws Exception {
        client.sendBytes(header);
        assertError(RpcException.PARSE_ERROR);
        assertEquals(1, exitCode.get(5, TimeUnit.SECONDS));
    }

    @Test
    void anEndlessHeaderEndsTheServer() throws Exception {
        client.sendBytes("x".repeat(5000));
        assertError(RpcException.PARSE_ERROR);
        assertEquals(1, exitCode.get(5, TimeUnit.SECONDS));
    }

    @Test
    void aMessageThatBreaksOffIsIgnored() throws Exception {
        client.sendBytes("Content-Length: 100\r\n\r\n{\"jsonrpc\"");
        connection.shutdownOutput();
        assertEquals(0, exitCode.get(5, TimeUnit.SECONDS));
        assertThrows(AssertionError.class, client::next);
    }
}
