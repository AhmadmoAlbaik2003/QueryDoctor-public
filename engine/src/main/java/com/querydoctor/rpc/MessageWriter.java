package com.querydoctor.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.analysis.AnalysisStage;
import java.io.IOException;
import java.io.PrintStream;

/** Writes the replies and notifications of the engine. May be used from any thread. */
final class MessageWriter {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final MessageStream stream;
    private final PrintStream log;

    MessageWriter(MessageStream stream, PrintStream log) {
        this.stream = stream;
        this.log = log;
    }

    void stage(AnalysisRequest request, AnalysisStage stage) {
        ObjectNode message = JsonNodeFactory.instance.objectNode().put("jsonrpc", "2.0");
        message.put("method", "analysis/progress");
        message.putObject("params").put("requestId", request.requestId()).put("stage", stage.name());
        send(message);
    }

    void run(String requestId, int done, int total) {
        ObjectNode message = JsonNodeFactory.instance.objectNode().put("jsonrpc", "2.0");
        message.put("method", "benchmark/progress");
        message.putObject("params").put("requestId", requestId).put("done", done).put("total", total);
        send(message);
    }

    void result(JsonNode id, JsonNode result) {
        ObjectNode message = JsonNodeFactory.instance.objectNode().put("jsonrpc", "2.0");
        message.set("id", id);
        message.set("result", result);
        send(message);
    }

    void error(JsonNode id, RpcException error) {
        ObjectNode message = JsonNodeFactory.instance.objectNode().put("jsonrpc", "2.0");
        message.set("id", id);
        message.putObject("error").put("code", error.code()).put("message", error.getMessage());
        send(message);
    }

    private void send(ObjectNode message) {
        try {
            stream.write(JSON.writeValueAsBytes(message));
        } catch (IOException e) {
            log.println("the extension no longer reads"); // Its stream ends too, which stops run().
        }
    }
}
