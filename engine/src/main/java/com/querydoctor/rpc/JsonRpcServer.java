package com.querydoctor.rpc;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.util.Optional;

/**
 * Serves the extension over JSON-RPC 2.0 (engine/PROTOCOL.md). One thread reads messages, so a
 * cancel is seen at once, and every request runs on a thread of its own.
 */
public final class JsonRpcServer {

    /** Raise it whenever an old extension could no longer understand this engine. */
    static final int PROTOCOL_VERSION = 1;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final MessageStream stream;
    private final MessageWriter writer;
    private final ActiveRequests requests;
    private final EngineMethods methods;
    private final String engineVersion;
    private boolean initialized;

    /** @param log receives method names, states and times, but never SQL, names or passwords */
    public JsonRpcServer(InputStream in, OutputStream out, PrintStream log, String engineVersion) {
        this.stream = new MessageStream(in, out);
        this.writer = new MessageWriter(stream, log);
        this.requests = new ActiveRequests(writer, log);
        this.methods = new EngineMethods(requests, writer, log);
        this.engineVersion = engineVersion;
    }

    /**
     * Runs until the extension closes the stream, which also happens when it crashes.
     *
     * @return exit code: 0 after a normal end, 1 when the stream became unreadable
     */
    public int run() {
        try {
            while (true) {
                Optional<byte[]> message;
                try {
                    message = stream.read();
                } catch (MessageStream.TooLargeException e) {
                    writer.error(NullNode.instance, new RpcException(RpcException.INVALID_REQUEST,
                            "The message is larger than " + MessageStream.MAX_BODY + " bytes."));
                    continue;
                }
                if (message.isEmpty()) {
                    return 0;
                }
                handle(message.get());
            }
        } catch (IOException e) {
            writer.error(NullNode.instance, new RpcException(RpcException.PARSE_ERROR, "The message header is wrong."));
            return 1;
        } finally {
            requests.stop();
        }
    }

    private void handle(byte[] body) {
        JsonNode message;
        try {
            message = JSON.readTree(body);
        } catch (IOException e) { // The body is in memory, so only its bytes can be wrong.
            writer.error(NullNode.instance,
                    new RpcException(RpcException.PARSE_ERROR, "The message is not valid JSON."));
            return;
        }
        if (!message.has("method") && (message.has("result") || message.has("error"))) {
            return; // A reply, but this server never asks anything.
        }
        JsonNode id = message.path("id");
        boolean validId = id.isTextual() || id.isNumber();
        boolean notification = id.isMissingNode();
        if (!message.path("jsonrpc").asText().equals("2.0") || !message.path("method").isTextual()
                || !(validId || notification)) {
            writer.error(validId ? id : NullNode.instance,
                    new RpcException(RpcException.INVALID_REQUEST, "The message is not a JSON-RPC 2.0 request."));
            return;
        }
        String method = message.get("method").textValue();
        JsonNode params = message.path("params");
        if (notification) {
            if (method.equals("$/cancelRequest")) {
                requests.cancel(params.path("id"));
            }
            return; // JSON-RPC forbids a reply, also to an unknown notification.
        }
        try {
            if (method.equals("initialize")) {
                initialize(id, params);
            } else if (initialized) {
                methods.start(id, method, params);
            } else {
                throw new RpcException(RpcException.NOT_INITIALIZED, "Send initialize first.");
            }
        } catch (RpcException e) {
            writer.error(id, e);
        }
    }

    private void initialize(JsonNode id, JsonNode params) throws RpcException {
        int version = Params.number(params, "protocolVersion", null, 1, Integer.MAX_VALUE);
        if (version != PROTOCOL_VERSION) {
            throw new RpcException(RpcException.WRONG_PROTOCOL_VERSION, "This engine uses protocol version "
                    + PROTOCOL_VERSION + ", but the extension uses " + version + ". Install matching versions.");
        }
        initialized = true;
        writer.result(id, JsonNodeFactory.instance.objectNode()
                .put("protocolVersion", PROTOCOL_VERSION).put("engineVersion", engineVersion));
    }
}
