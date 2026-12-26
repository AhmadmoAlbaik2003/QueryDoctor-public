package com.querydoctor.rpc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.querydoctor.db.ConnectionProfile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Damaged messages. The server must answer or ignore each one and still work afterwards. No message
 * may lead to another computer: port 1 of this one refuses, and the host is never changed to
 * something that could be looked up.
 */
@Timeout(120)
class HostileMessageTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> VALUES = List.of("null", "true", "-1", "0", "1.5", "1e400",
            "99999999999999999999", "\"\"", "\"DELETE FROM t\"", "\"\\u0000\"", "\"\\ud800\"", "[]", "{}", "[null]",
            "[{}]", "[1]", "\"initialize\"", "\"$/cancelRequest\"", "\"2.0\"");

    private record Outcome(int exitCode, List<JsonNode> sent, String log) {
    }

    private static byte[] framed(byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(body);
        return out.toByteArray();
    }

    private static Outcome serve(byte[] input) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        int exitCode = new JsonRpcServer(new ByteArrayInputStream(input), out, new PrintStream(log), "test").run();
        List<JsonNode> sent = new ArrayList<>();
        MessageStream replies = new MessageStream(new ByteArrayInputStream(out.toByteArray()), new ByteArrayOutputStream());
        for (Optional<byte[]> next = replies.read(); next.isPresent(); next = replies.read()) {
            sent.add(JSON.readTree(next.get()));
        }
        return new Outcome(exitCode, sent, log.toString());
    }


    private static ObjectNode request(String method) {
        ObjectNode params = TestClient.analysis(
                new ConnectionProfile("p", "127.0.0.1", 1, "d", "u", "hidden-password", "public"),
                "SELECT id FROM t WHERE s = $1 ORDER BY id LIMIT 5");
        params.putArray("parameters").addObject().put("type", "text").put("value", "hidden-value");
        params.putObject("options").put("deadlineSeconds", 5).put("beamWidth", 4);
        params.put("benchmarkId", "local").put("runs", 2).putArray("candidates").add("(id)");
        ObjectNode message = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", 1).put("method", method);
        message.set("params", params);
        return message;
    }

    private static void change(ObjectNode message, Random random) throws Exception {
        List<ObjectNode> objects = new ArrayList<>(List.of(message));
        for (String field : List.of("params", "profile", "options")) {
            JsonNode next = objects.getLast().path(field);
            next = next.isObject() ? next : message.path("params").path(field);
            if (next instanceof ObjectNode object) {
                objects.add(object);
            }
        }
        ObjectNode object = objects.get(random.nextInt(objects.size()));
        List<String> fields = new ArrayList<>();
        object.fieldNames().forEachRemaining(fields::add);
        if (fields.isEmpty()) {
            return;
        }
        String field = fields.get(random.nextInt(fields.size()));
        if (random.nextInt(4) == 0) {
            object.remove(field);
            return;
        }
        JsonNode value = JSON.readTree(VALUES.get(random.nextInt(VALUES.size())));
        if (field.equals("host") && value.isTextual()) {
            value = JSON.getNodeFactory().textNode("a/b"); // Refused before any name is looked up.
        }
        object.set(field, value);
    }

    @Test
    void damagedMessagesNeverStopTheServer() throws Exception {
        Random random = new Random(20261222);
        for (int round = 0; round < 60; round++) {
            ByteArrayOutputStream input = new ByteArrayOutputStream();
            input.writeBytes(framed("{\"jsonrpc\":\"2.0\",\"id\":\"start\",\"method\":\"initialize\",\"params\":{\"protocolVersion\":1}}"
                    .getBytes(StandardCharsets.UTF_8)));
            for (int i = 0; i < 40; i++) {
                ObjectNode message = request(
                        List.of("connection/test", "analysis/run", "benchmark/run").get(random.nextInt(3)));
                message.put("id", i);
                for (int change = random.nextInt(3); change >= 0; change--) {
                    change(message, random);
                }
                byte[] body = JSON.writeValueAsBytes(message);
                if (random.nextInt(4) == 0) {
                    // Broken text. A host without a meaning keeps these from being sent anywhere.
                    body = new String(body, StandardCharsets.UTF_8).replace("127.0.0.1", "////")
                            .getBytes(StandardCharsets.UTF_8);
                    body[random.nextInt(body.length)] = (byte) random.nextInt(256);
                }
                input.writeBytes(framed(body));
            }
            input.writeBytes(framed("{\"jsonrpc\":\"2.0\",\"id\":\"end\",\"method\":\"nothing\"}"
                    .getBytes(StandardCharsets.UTF_8)));
            Outcome outcome = serve(input.toByteArray());

            assertEquals(0, outcome.exitCode(), "round " + round);
            assertTrue(outcome.sent().stream().anyMatch(m -> m.path("id").asText().equals("end")), "round " + round);
            for (JsonNode message : outcome.sent()) {
                assertFalse(message.path("error").path("code").asInt() == RpcException.INTERNAL_ERROR,
                        "round " + round + ": " + outcome.log());
                assertFalse(message.toString().contains("hidden-"), message.toString());
            }
            assertFalse(outcome.log().contains("hidden-") || outcome.log().contains("internal error"), outcome.log());
        }
    }

    @Test
    void damagedHeadersEndTheServerWithoutACrash() throws Exception {
        Random random = new Random(20261222);
        byte[] good = framed("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"x\"}".getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 5_000; i++) {
            byte[] input = new byte[good.length * 2];
            System.arraycopy(good, 0, input, 0, good.length);
            System.arraycopy(good, 0, input, good.length, good.length);
            for (int change = random.nextInt(4); change >= 0; change--) {
                input[random.nextInt(input.length)] = (byte) random.nextInt(256);
            }
            int exitCode = serve(input).exitCode();
            assertTrue(exitCode == 0 || exitCode == 1);
        }
    }
}
