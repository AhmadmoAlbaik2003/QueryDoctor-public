package com.querydoctor.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.benchmark.BenchmarkMeasurement;
import com.querydoctor.model.benchmark.BenchmarkMeasurement.Timing;
import com.querydoctor.model.benchmark.BenchmarkReport;
import com.querydoctor.model.benchmark.BenchmarkResult;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.plan.PlanNode;
import com.querydoctor.model.query.TextRange;
import com.querydoctor.model.schema.DatabaseInfo;

/**
 * The report as JSON, written by hand because the extension relies on every name in it. A missing
 * value is left out. The SQL is not repeated, because the extension already has it.
 */
final class ReportJson {

    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private ReportJson() {
    }

    static ObjectNode report(AnalysisReport report) {
        ObjectNode json = JSON.objectNode();
        json.put("requestId", report.request().requestId());
        json.put("documentVersion", report.request().documentVersion());
        json.put("status", report.status().name());
        report.problem().ifPresent(problem -> {
            ObjectNode node = json.putObject("problem").put("message", problem.message());
            problem.source().ifPresent(source -> node.set("source", range(source)));
        });
        report.database().ifPresent(database -> json.set("database", database(database)));
        report.baseline().ifPresent(plan -> {
            ObjectNode node = json.putObject("baseline");
            node.put("evidenceKind", plan.evidenceKind().name());
            node.set("root", planNode(plan.root()));
        });

        ArrayNode findings = json.putArray("findings");
        report.findings().forEach(finding -> findings.add(finding(finding)));

        ArrayNode recommendations = json.putArray("recommendations");
        report.recommendations().forEach(recommendation -> recommendations.add(recommendation(recommendation)));

        ArrayNode dropped = json.putArray("dropped");
        report.dropped().forEach(candidate -> {
            ObjectNode node = dropped.addObject();
            node.set("candidate", candidate(candidate.candidate()));
            node.put("reason", candidate.reason().name());
            node.put("detail", candidate.detail());
            candidate.evaluation().ifPresent(e -> node.set("evaluation", evaluation(e)));
        });

        ArrayNode limitations = json.putArray("limitations");
        report.limitations().forEach(limitations::add);

        ObjectNode metrics = json.putObject("metrics").put("plannerCalls", report.metrics().plannerCalls());
        ObjectNode times = metrics.putObject("stageMillis");
        report.metrics().stageTimes().forEach((stage, time) -> times.put(stage.name(), time.toNanos() / 1e6));
        return json;
    }

    /** The benchmark report. The analysis on the benchmark database is included as a whole. */
    static ObjectNode benchmark(BenchmarkReport report) {
        ObjectNode json = JSON.objectNode();
        json.put("requestId", report.request().analysis().requestId());
        json.put("status", report.status().name());
        report.problem().ifPresent(problem -> json.putObject("problem").put("message", problem.message()));
        report.analysis().ifPresent(analysis -> json.set("analysis", report(analysis)));
        json.put("runs", report.request().runs());
        ArrayNode results = json.putArray("results");
        double noise = report.request().analysis().options().noiseThreshold();
        for (BenchmarkResult result : report.results()) {
            BenchmarkMeasurement m = result.measurement();
            ObjectNode node = results.addObject();
            node.set("recommendation", recommendation(result.recommendation()));
            node.set("without", timing(m.without()));
            node.set("with", timing(m.with()));
            node.put("measuredReduction", m.measuredReduction());
            node.put("costWithout", m.costWithout()).put("costWith", m.costWith());
            node.put("indexUsed", m.indexUsed()).put("sizeBytes", m.sizeBytes()).put("rows", m.rows());
            result.directionAgrees(noise).ifPresent(agrees -> node.put("directionAgrees", agrees));
        }
        ArrayNode limitations = json.putArray("limitations");
        report.limitations().forEach(limitations::add);
        return json.put("elapsedMillis", report.elapsed().toNanos() / 1e6);
    }

    private static ObjectNode timing(Timing timing) {
        return JSON.objectNode().put("medianMillis", timing.medianMillis())
                .put("lowerQuartileMillis", timing.lowerQuartileMillis())
                .put("upperQuartileMillis", timing.upperQuartileMillis());
    }

    private static ObjectNode recommendation(Recommendation recommendation) {
        ObjectNode node = JSON.objectNode();
        node.set("candidate", candidate(recommendation.candidate()));
        node.put("evidenceLevel", recommendation.evidenceLevel().name());
        node.put("confidence", recommendation.confidence().name());
        recommendation.evaluation().ifPresent(e -> node.set("evaluation", evaluation(e)));
        ArrayNode warnings = node.putArray("warnings");
        recommendation.warnings().forEach(warnings::add);
        return node;
    }

    static ObjectNode database(DatabaseInfo database) {
        ObjectNode json = JSON.objectNode().put("serverVersion", database.serverVersion());
        database.hypoPgVersion().ifPresent(version -> json.put("hypoPgVersion", version));
        return json;
    }

    private static ObjectNode finding(PlanFinding finding) {
        ObjectNode json = JSON.objectNode().put("ruleId", finding.ruleId());
        finding.nodePath().ifPresent(path -> json.put("nodePath", path));
        json.put("severity", finding.severity().name());
        json.put("evidence", finding.evidence());
        ArrayNode sources = json.putArray("sources");
        finding.sources().forEach(source -> sources.add(range(source)));
        return json;
    }

    /** Offsets count UTF-16 units, in Java as in JavaScript. */
    private static ObjectNode range(TextRange range) {
        return JSON.objectNode().put("start", range.start()).put("end", range.end());
    }

    private static ObjectNode candidate(IndexCandidate candidate) {
        return JSON.objectNode().put("table", candidate.relationName()).put("keys", candidate.keyList())
                .put("ddl", candidate.toDdl() + ";").put("rationale", candidate.rationale());
    }

    private static ObjectNode evaluation(CandidateEvaluation evaluation) {
        ObjectNode json = JSON.objectNode().put("status", evaluation.status().name());
        evaluation.baselineRootCost().ifPresent(cost -> json.put("baselineRootCost", cost));
        evaluation.candidateRootCost().ifPresent(cost -> json.put("candidateRootCost", cost));
        evaluation.estimatedSizeBytes().ifPresent(size -> json.put("estimatedSizeBytes", size));
        evaluation.reduction().ifPresent(reduction -> json.put("reduction", reduction));
        return json.put("candidateUsedInPlan", evaluation.candidateUsedInPlan());
    }

    private static ObjectNode planNode(PlanNode node) {
        ObjectNode json = JSON.objectNode().put("nodeType", node.nodeType());
        node.relationName().ifPresent(name -> json.put("relationName", name));
        node.indexName().ifPresent(name -> json.put("indexName", name));
        json.put("startupCost", node.startupCost()).put("totalCost", node.totalCost());
        json.put("estimatedRows", node.estimatedRows());
        node.actualRowsPerLoop().ifPresent(rows -> json.put("actualRowsPerLoop", rows));
        node.actualLoops().ifPresent(loops -> json.put("actualLoops", loops));
        ArrayNode children = json.putArray("children");
        node.children().forEach(child -> children.add(planNode(child)));
        return json;
    }
}
