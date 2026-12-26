package com.querydoctor.plan;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.querydoctor.model.plan.EvidenceKind;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.plan.PlanNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Reads the JSON of EXPLAIN. Works the same for a live plan and for a saved one. */
public final class ExecutionPlanParser {

    static final int MAX_DEPTH = 100;
    static final int MAX_LENGTH = 5_000_000;

    private static final ObjectMapper JSON = new ObjectMapper();

    public ExecutionPlan parse(String json, String serverVersion) throws PlanFormatException {
        if (json.length() > MAX_LENGTH) {
            throw new PlanFormatException("The plan is too large.");
        }
        JsonNode document;
        try {
            document = JSON.readTree(json);
        } catch (JsonProcessingException e) {
            // The cause is left out because its message may repeat the plan text.
            throw new PlanFormatException("The plan is not valid JSON. Use EXPLAIN (FORMAT JSON).");
        }
        // EXPLAIN returns a list with one entry per statement.
        if (document.isArray() && document.size() == 1) {
            document = document.get(0);
        }
        if (!document.path("Plan").isObject()) {
            throw new PlanFormatException("The JSON holds no single execution plan.");
        }
        PlanNode root = node(document.get("Plan"), 1);
        EvidenceKind kind = root.actualLoops().isPresent() ? EvidenceKind.MEASURED : EvidenceKind.ESTIMATED;
        return new ExecutionPlan(serverVersion, kind, root);
    }

    private static PlanNode node(JsonNode json, int depth) throws PlanFormatException {
        if (depth > MAX_DEPTH) {
            throw new PlanFormatException("The plan is nested too deeply.");
        }
        List<PlanNode> children = new ArrayList<>();
        for (JsonNode child : json.path("Plans")) {
            children.add(node(child, depth + 1));
        }
        List<String> sortKeys = new ArrayList<>();
        json.path("Sort Key").forEach(key -> sortKeys.add(key.asText()));

        Optional<Double> loops = number(json, "Actual Loops");
        boolean ran = loops.isPresent() && loops.get() > 0;
        return new PlanNode(
                text(json, "Node Type").orElseThrow(() -> new PlanFormatException("A plan step has no type.")),
                text(json, "Relation Name"),
                text(json, "Alias"),
                text(json, "Index Name"),
                required(json, "Startup Cost"),
                required(json, "Total Cost"),
                required(json, "Plan Rows"),
                // PostgreSQL prints 0 rows for a step that never ran, which is not a measurement.
                ran ? number(json, "Actual Rows") : Optional.empty(),
                loops,
                json.has("Filter"),
                json.path("Parallel Aware").asBoolean(false),
                json.path("Workers Planned").asInt(0),
                sortKeys,
                children);
    }

    /** A missing number must not turn into a zero, which would look like a very cheap plan. */
    private static double required(JsonNode json, String field) throws PlanFormatException {
        return number(json, field).orElseThrow(() -> new PlanFormatException(
                "A plan step has no \"" + field + "\". Do not use COSTS OFF."));
    }

    private static Optional<Double> number(JsonNode json, String field) {
        JsonNode value = json.path(field);
        // A number like 1e400 is infinite as a double, and no report can hold that.
        return value.isNumber() && Double.isFinite(value.asDouble()) ? Optional.of(value.asDouble()) : Optional.empty();
    }

    private static Optional<String> text(JsonNode json, String field) {
        JsonNode value = json.path(field);
        return value.isTextual() ? Optional.of(value.asText()) : Optional.empty();
    }
}
