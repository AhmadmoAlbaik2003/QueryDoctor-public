package com.querydoctor.rpc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.querydoctor.model.benchmark.BenchmarkRequest;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class BenchmarkParamsTest {

    private static final String BASE = """
            "requestId": "r", "sql": "SELECT 1", "documentVersion": 1, "benchmarkId": "local",
            "profile": { "id": "b", "host": "localhost", "database": "qd_bench", "user": "qd_bench" }""";

    private static JsonNode json(String text) throws Exception {
        return new ObjectMapper().readTree(text);
    }

    @Test
    void defaults() throws Exception {
        BenchmarkRequest request = Params.benchmarkRequest(json("{" + BASE + "}"));
        assertEquals("local", request.benchmarkId());
        assertEquals(30, request.runs());
        assertEquals(3, request.warmups());
        assertEquals(List.of(), request.keys());
        assertEquals(Duration.ofMinutes(10), request.deadline());
        assertEquals("SELECT 1", request.analysis().sql());
    }

    @Test
    void givenValues() throws Exception {
        BenchmarkRequest request = Params.benchmarkRequest(json("{" + BASE
                + ", \"runs\": 5, \"warmups\": 0, \"benchmarkSeconds\": 60, \"candidates\": [\"(a, b DESC)\"]}"));
        assertEquals(5, request.runs());
        assertEquals(0, request.warmups());
        assertEquals(List.of("(a, b DESC)"), request.keys());
        assertEquals(Duration.ofSeconds(60), request.deadline());
    }

    @Test
    void wrongValuesNameTheField() {
        RpcException runs = assertThrows(RpcException.class,
                () -> Params.benchmarkRequest(json("{" + BASE + ", \"runs\": 0}")));
        assertTrue(runs.getMessage().contains("runs"));
        RpcException keys = assertThrows(RpcException.class,
                () -> Params.benchmarkRequest(json("{" + BASE + ", \"candidates\": [1]}")));
        assertTrue(keys.getMessage().contains("candidates"));
        RpcException id = assertThrows(RpcException.class, () -> Params.benchmarkRequest(
                json("{" + BASE.replace("\"benchmarkId\": \"local\",", "") + "}")));
        assertTrue(id.getMessage().contains("benchmarkId"));
    }
}
