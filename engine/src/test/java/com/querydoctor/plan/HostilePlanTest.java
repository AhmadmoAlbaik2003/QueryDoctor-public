package com.querydoctor.plan;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.model.schema.TableMetadata;
import com.querydoctor.parse.SqlFeatureExtractor;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Thousands of damaged plans, because a user can also load a saved plan from a file. The seed is fixed. */
class HostilePlanTest {

    private static final int PLANS = 6_000;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> NAMES = List.of("running-query", "running-query-1m", "running-query-analyzed",
            "running-query-bitmap", "hash-join-1m", "nested-loop-many", "estimate-gap", "seq-scan-rare-limit");
    private static final List<String> VALUES = List.of("null", "true", "-1", "0", "1e308", "1e400", "99999999999999999999",
            "\"\"", "\"x\"", "[]", "{}", "[null]", "[[]]", "[{}]", "{\"Plan\": 1}", "\"Limit\"", "\"Sort\"",
            "\"Nested Loop\"", "\"Bitmap Heap Scan\"", "\"Gather\"", "\"Seq Scan\"");

    @Test
    void aDamagedPlanIsReadOrRefusedWithAReason() throws Exception {
        QueryFeatures features = new SqlFeatureExtractor().extract(
                "SELECT o.id FROM orders o JOIN order_items i ON i.order_id = o.id WHERE o.customer_id = 1 "
                        + "AND o.status = 'PAID' ORDER BY o.created_at LIMIT 20", List.of()).features();
        SchemaMetadata metadata = new SchemaMetadata(List.of(
                new TableMetadata(1, "public", "orders", Optional.of(100_000L), false, List.of()),
                new TableMetadata(2, "public", "order_items", Optional.of(300_000L), false, List.of())), List.of());
        List<String> plans = new ArrayList<>();
        for (String name : NAMES) {
            plans.add(PlanDiagnosisTest.plan(name));
        }
        Random random = new Random(20261222);
        int read = 0;
        for (int i = 0; i < PLANS; i++) {
            String plan = plans.get(random.nextInt(plans.size()));
            String json = i % 3 == 0 ? cut(plan, random) : changed(plan, random);
            try {
                ExecutionPlan parsed = new ExecutionPlanParser().parse(json, "18.7");
                read++;
                new PlanDiagnosisEngine().diagnose(parsed, features, metadata, AnalysisOptions.DEFAULTS)
                        .forEach(finding -> assertFalse(finding.evidence().isBlank()));
            } catch (PlanFormatException e) {
                assertFalse(e.getMessage().isBlank());
            } catch (RuntimeException | Error e) {
                throw new AssertionError("plan " + i + ": " + json, e);
            }
        }
        assertTrue(read > PLANS / 5 && read < PLANS * 9 / 10, "read: " + read);
    }

    private static String cut(String json, Random random) {
        int at = random.nextInt(json.length());
        int end = Math.min(json.length(), at + 1 + random.nextInt(30));
        return switch (random.nextInt(3)) {
            case 0 -> json.substring(0, at);
            case 1 -> json.substring(0, at) + json.substring(end);
            default -> json.substring(0, at) + (char) random.nextInt(0x10000) + json.substring(at);
        };
    }

    /** Still valid JSON, but with fields removed or holding something else. */
    private static String changed(String json, Random random) throws Exception {
        JsonNode document = JSON.readTree(json);
        for (int change = random.nextInt(3); change >= 0; change--) {
            List<ObjectNode> objects = new ArrayList<>();
            collect(document, objects);
            if (objects.isEmpty()) {
                break;
            }
            ObjectNode object = objects.get(random.nextInt(objects.size()));
            List<String> fields = new ArrayList<>();
            object.fieldNames().forEachRemaining(fields::add);
            if (fields.isEmpty()) {
                continue;
            }
            String field = fields.get(random.nextInt(fields.size()));
            if (random.nextInt(3) == 0) {
                object.remove(field);
            } else {
                object.set(field, JSON.readTree(VALUES.get(random.nextInt(VALUES.size()))));
            }
        }
        return JSON.writeValueAsString(document);
    }

    private static void collect(JsonNode node, List<ObjectNode> objects) {
        if (node instanceof ObjectNode object) {
            objects.add(object);
        }
        if (node instanceof ObjectNode || node instanceof ArrayNode) {
            node.forEach(child -> collect(child, objects));
        }
    }
}
