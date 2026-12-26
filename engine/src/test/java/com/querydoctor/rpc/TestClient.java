package com.querydoctor.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.querydoctor.db.ConnectionProfile;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** The extension's side of the protocol. */
final class TestClient {

    static final ObjectMapper JSON = new ObjectMapper();

    private final OutputStream raw;
    private final MessageStream stream;
    /** Stages reported so far. */
    final List<String> progress = new ArrayList<>();

    TestClient(InputStream fromServer, OutputStream toServer) {
        raw = toServer;
        stream = new MessageStream(fromServer, toServer);
    }

    void sendBytes(String text) throws IOException {
        raw.write(text.getBytes(StandardCharsets.UTF_8));
        raw.flush();
    }

    void sendJson(String json) throws IOException {
        stream.write(json.getBytes(StandardCharsets.UTF_8));
    }

    void request(Object id, String method, JsonNode params) throws IOException {
        ObjectNode message = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", method);
        message.set("id", JSON.valueToTree(id));
        message.set("params", params);
        stream.write(JSON.writeValueAsBytes(message));
    }

    void initialize() throws Exception {
        request(0, "initialize", JSON.createObjectNode().put("protocolVersion", 1));
        JsonNode reply = reply();
        if (!reply.path("result").path("protocolVersion").asText().equals("1")) {
            throw new AssertionError(reply.toString());
        }
    }

    void cancel(Object id) throws IOException {
        ObjectNode message = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", "$/cancelRequest");
        message.putObject("params").set("id", JSON.valueToTree(id));
        stream.write(JSON.writeValueAsBytes(message));
    }

    /** The next message of any kind. */
    JsonNode next() throws Exception {
        return JSON.readTree(stream.read().orElseThrow(() -> new AssertionError("the server closed the stream")));
    }

    /** The next reply. Progress messages before it are collected. */
    JsonNode reply() throws Exception {
        while (true) {
            JsonNode message = next();
            if (!message.has("method")) {
                return message;
            }
            progress.add(message.path("params").path("stage").asText());
        }
    }

    void awaitStage(String stage) throws Exception {
        while (!progress.contains(stage)) {
            JsonNode message = next();
            if (!message.has("method")) {
                throw new AssertionError("ended before " + stage + ": " + message);
            }
            progress.add(message.path("params").path("stage").asText());
        }
    }

    static ObjectNode profile(ConnectionProfile p) {
        ObjectNode params = JSON.createObjectNode();
        params.putObject("profile").put("id", p.id()).put("host", p.host()).put("port", p.port())
                .put("database", p.database()).put("user", p.user()).put("password", p.password());
        return params;
    }

    static ObjectNode analysis(ConnectionProfile profile, String sql) {
        return profile(profile).put("requestId", "r1").put("sql", sql).put("documentVersion", 7);
    }
}
