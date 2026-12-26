package com.querydoctor.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.benchmark.BenchmarkRequest;
import com.querydoctor.model.query.TypedParameter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Reads the parameters of a request. Errors name the field and never its value. */
final class Params {

    private Params() {
    }

    static AnalysisRequest analysisRequest(JsonNode params) throws RpcException {
        JsonNode profile = object(params, "profile");
        List<TypedParameter> parameters = new ArrayList<>();
        JsonNode list = params.path("parameters");
        if (!list.isArray() && !isAbsent(list)) {
            throw invalid("parameters", "a list");
        }
        for (JsonNode parameter : list) {
            parameters.add(new TypedParameter(text(parameter, "type"), text(parameter, "value")));
        }
        return new AnalysisRequest(text(params, "requestId"), text(params, "sql"), parameters, text(profile, "id"),
                number(params, "documentVersion", null, 0, Integer.MAX_VALUE),
                optionalText(params, "savedPlan"), options(params.path("options")));
    }

    /** The analysis part comes from the same fields as in analysis/run. */
    static BenchmarkRequest benchmarkRequest(JsonNode params) throws RpcException {
        List<String> keys = new ArrayList<>();
        JsonNode list = params.path("candidates");
        if (!list.isArray() && !isAbsent(list)) {
            throw invalid("candidates", "a list");
        }
        for (JsonNode key : list) {
            if (!key.isTextual()) {
                throw invalid("candidates", "a list of key lists");
            }
            keys.add(key.textValue());
        }
        return new BenchmarkRequest(analysisRequest(params), text(params, "benchmarkId"),
                number(params, "runs", BenchmarkRequest.DEFAULT_RUNS, 1, 200),
                number(params, "warmups", BenchmarkRequest.DEFAULT_WARMUPS, 0, 20), keys,
                Duration.ofSeconds(number(params, "benchmarkSeconds",
                        (int) BenchmarkRequest.DEFAULT_DEADLINE.toSeconds(), 10, 3600)));
    }

    private static AnalysisOptions options(JsonNode options) throws RpcException {
        if (!options.isObject() && !isAbsent(options)) {
            throw invalid("options", "an object");
        }
        AnalysisOptions d = AnalysisOptions.DEFAULTS;
        return new AnalysisOptions(
                number(options, "beamWidth", d.beamWidth(), 1, 16),
                number(options, "maxKeyColumns", d.maxKeyColumns(), 1, 8),
                number(options, "plannerCallBudget", d.plannerCallBudget(), 0, 50),
                d.noiseThreshold(), d.minRows(), d.sortLimitFactor(),
                Duration.ofSeconds(number(options, "deadlineSeconds", (int) d.deadline().toSeconds(), 1, 600)));
    }

    static ConnectionProfile profile(JsonNode params) throws RpcException {
        JsonNode profile = object(params, "profile");
        try {
            return new ConnectionProfile(text(profile, "id"), text(profile, "host"),
                    number(profile, "port", 5432, 1, 65_535), text(profile, "database"), text(profile, "user"),
                    optionalText(profile, "password").orElse(""), optionalText(profile, "schema").orElse("public"),
                    optionalText(profile, "rootCertificate"));
        } catch (IllegalArgumentException e) {
            throw new RpcException(RpcException.INVALID_PARAMS, e.getMessage());
        }
    }

    /** @param fallback {@code null} when the number is required */
    static int number(JsonNode object, String field, Integer fallback, int min, int max) throws RpcException {
        JsonNode value = object.path(field);
        if (isAbsent(value) && fallback != null) {
            return fallback;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt()
                || value.intValue() < min || value.intValue() > max) {
            throw invalid(field, "a whole number from " + min + " to " + max);
        }
        return value.intValue();
    }

    private static JsonNode object(JsonNode params, String field) throws RpcException {
        if (!params.path(field).isObject()) {
            throw invalid(field, "an object");
        }
        return params.get(field);
    }

    private static String text(JsonNode object, String field) throws RpcException {
        return optionalText(object, field).orElseThrow(() -> invalid(field, "a text"));
    }

    private static Optional<String> optionalText(JsonNode object, String field) throws RpcException {
        JsonNode value = object.path(field);
        if (isAbsent(value)) {
            return Optional.empty();
        }
        if (!value.isTextual()) {
            throw invalid(field, "a text");
        }
        return Optional.of(value.textValue());
    }

    private static boolean isAbsent(JsonNode value) {
        return value.isMissingNode() || value.isNull();
    }

    private static RpcException invalid(String field, String expected) {
        return new RpcException(RpcException.INVALID_PARAMS, "The field " + field + " must be " + expected + ".");
    }
}
